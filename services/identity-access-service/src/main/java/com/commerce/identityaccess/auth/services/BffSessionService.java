package com.commerce.identityaccess.auth.services;

import com.commerce.identityaccess.auth.configs.AuthProperties;
import com.commerce.identityaccess.auth.exceptions.AuthenticationFailureException;
import com.commerce.identityaccess.auth.exceptions.BffLogoutUnavailableException;
import com.commerce.identityaccess.auth.exceptions.MissingSessionException;
import com.commerce.identityaccess.auth.models.BffSessionAuthorityEntity;
import com.commerce.identityaccess.auth.models.BffSessionEntity;
import com.commerce.identityaccess.auth.models.CreatedBffSession;
import com.commerce.identityaccess.auth.models.OidcTokenBundle;
import com.commerce.identityaccess.auth.models.PrincipalContext;
import com.commerce.identityaccess.auth.models.PrincipalKind;
import com.commerce.identityaccess.auth.models.ResolvedBffSession;
import com.commerce.identityaccess.auth.models.ValidatedOidcPrincipal;
import com.commerce.identityaccess.auth.repositories.BffSessionAuthorityRepository;
import com.commerce.identityaccess.auth.repositories.BffSessionRepository;
import com.commerce.identityaccess.customeraccount.models.CustomerAccount;
import com.commerce.identityaccess.customeraccount.services.CustomerAccountService;
import com.commerce.identityaccess.customeraccount.services.PrincipalAccessService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BffSessionService {
    private final BffSessionRepository sessionRepository;
    private final BffSessionAuthorityRepository authorityRepository;
    private final VersionedCryptoService cryptoService;
    private final TokenBundleCodec tokenBundleCodec;
    private final AuthProperties properties;
    private final CustomerAccountService customerAccountService;
    private final PrincipalAccessService principalAccessService;
    private final KeycloakSessionLogout keycloakLogout;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;

    BffSessionService(
            BffSessionRepository sessionRepository,
            BffSessionAuthorityRepository authorityRepository,
            VersionedCryptoService cryptoService,
            TokenBundleCodec tokenBundleCodec,
            AuthProperties properties,
            CustomerAccountService customerAccountService,
            PrincipalAccessService principalAccessService,
            KeycloakSessionLogout keycloakLogout,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.sessionRepository = sessionRepository;
        this.authorityRepository = authorityRepository;
        this.cryptoService = cryptoService;
        this.tokenBundleCodec = tokenBundleCodec;
        this.properties = properties;
        this.customerAccountService = customerAccountService;
        this.principalAccessService = principalAccessService;
        this.keycloakLogout = keycloakLogout;
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Transactional
    public CreatedBffSession create(ValidatedOidcPrincipal principal, OidcTokenBundle tokenBundle) {
        String oidcSessionId = principal.oidcSessionId();
        if (oidcSessionId != null) {
            lockProviderSession(principal.issuer(), oidcSessionId);
            if (sessionRepository.existsByIssuerAndOidcSessionIdAndStatus(
                    principal.issuer(), oidcSessionId, "REVOKED")) {
                throw new AuthenticationFailureException("keycloak_login_already_ended");
            }
        }
        Instant now = clock.instant();
        CustomerAccount customerAccount = principal.kind() == PrincipalKind.CUSTOMER
                ? customerAccountService.establish(principal.issuer(), principal.subject())
                : null;
        UUID accountId = customerAccount == null ? null : customerAccount.accountId();
        Long securityEpoch = customerAccount == null ? null : customerAccount.securityEpoch();
        String rawHandle = cryptoService.randomUrlValue();
        String csrfToken = cryptoService.csrfToken(rawHandle);
        byte[] tokenBytes = tokenBundleCodec.encode(tokenBundle);
        VersionedCryptoService.EncryptedValue encryptedTokens = cryptoService.encrypt("bff-token-bundle", tokenBytes);
        BffSessionEntity session = new BffSessionEntity(
                java.util.UUID.randomUUID(),
                cryptoService.hmac("bff-session-handle", rawHandle.getBytes(StandardCharsets.US_ASCII)),
                cryptoService.hmac("bff-csrf-verifier", csrfToken.getBytes(StandardCharsets.US_ASCII)),
                encryptedTokens.keyId(),
                encryptedTokens.ciphertext(),
                principal.kind(),
                principal.issuer(),
                principal.subject(),
                accountId,
                securityEpoch,
                oidcSessionId,
                now,
                min(now.plus(properties.sessionIdleTtl()), now.plus(properties.sessionAbsoluteTtl())),
                now.plus(properties.sessionAbsoluteTtl()));
        sessionRepository.save(session);
        authorityRepository.saveAll(principal.authorities().stream()
                .map(authority -> new BffSessionAuthorityEntity(session.getSessionId(), authority))
                .toList());
        return new CreatedBffSession(
                rawHandle,
                new PrincipalContext(
                        session.getSessionId(),
                        principal.issuer(),
                        principal.subject(),
                        principal.kind(),
                        accountId,
                        securityEpoch,
                        now,
                        principal.authorities()));
    }

    @Transactional
    public ResolvedBffSession resolve(String rawHandle) {
        Instant now = clock.instant();
        BffSessionEntity session = sessionForHandle(rawHandle);
        if (logoutExpired(session, now)) {
            throw new MissingSessionException();
        }
        if (!"ACTIVE".equals(session.getStatus())) {
            throw MissingSessionException.revokedSession();
        }
        String csrfToken = csrfToken(session, rawHandle);
        Set<String> authorities = authorityRepository.findAllBySessionId(session.getSessionId()).stream()
                .map(BffSessionAuthorityEntity::getAuthorityCode)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        PrincipalContext principal = principal(session, authorities);
        if (principal.kind() == PrincipalKind.CUSTOMER) {
            principalAccessService.requireActiveCustomer(principal);
        }
        session.touch(now, min(now.plus(properties.sessionIdleTtl()), session.getAbsoluteExpiresAt()));
        return new ResolvedBffSession(principal, csrfToken);
    }

    @Transactional(readOnly = true)
    public ResolvedBffSession resolveForLogout(String rawHandle) {
        BffSessionEntity session = sessionForHandle(rawHandle);
        if (logoutExpired(session, clock.instant())) {
            throw new MissingSessionException();
        }
        return new ResolvedBffSession(principal(session, Set.of()), csrfToken(session, rawHandle));
    }

    @Transactional(readOnly = true)
    public String resolveMaintainerAccessToken(PrincipalContext principal) {
        if (principal.kind() != PrincipalKind.CATALOG_MAINTAINER
                || !principal.authorities().contains("ROLE_CATALOG_MAINTAINER")) {
            throw new MissingSessionException();
        }
        return tokens(activeSession(principal)).accessToken();
    }

    @Transactional(readOnly = true)
    public String resolveCustomerAccessToken(PrincipalContext principal) {
        if (principal.kind() != PrincipalKind.CUSTOMER) {
            throw new MissingSessionException();
        }
        return tokens(activeSession(principal)).accessToken();
    }

    public void logout(PrincipalContext principal) {
        BffSessionEntity revoked;
        try {
            revoked = transactions.execute(status -> revokeLogin(principal));
        } catch (DataAccessException | TransactionException exception) {
            throw new BffLogoutUnavailableException(exception);
        }
        if (revoked == null) {
            throw new BffLogoutUnavailableException();
        }
        String refreshToken;
        try {
            refreshToken = tokens(revoked).refreshToken();
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new BffLogoutUnavailableException(exception);
        }
        if (refreshToken == null) {
            throw new BffLogoutUnavailableException();
        }
        keycloakLogout.endLogin(refreshToken);
    }

    private BffSessionEntity revokeLogin(PrincipalContext principal) {
        BffSessionEntity session = sessionForPrincipal(principal);
        if (logoutExpired(session, clock.instant())) {
            throw new MissingSessionException();
        }
        String oidcSessionId = session.getOidcSessionId();
        if (oidcSessionId != null) {
            lockProviderSession(session.getIssuer(), oidcSessionId);
        }
        sessionRepository.revokeLoginSessions(session.getSessionId(), session.getIssuer(), oidcSessionId);
        return session;
    }

    private void lockProviderSession(String issuer, String oidcSessionId) {
        // A callback that already exchanged its code must observe a concurrent revocation.
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:providerSession, 0))")
                .param("providerSession", issuer + "\n" + oidcSessionId)
                .query((result, row) -> true)
                .single();
    }

    private BffSessionEntity activeSession(PrincipalContext principal) {
        BffSessionEntity session = sessionForPrincipal(principal);
        if (!"ACTIVE".equals(session.getStatus()) || logoutExpired(session, clock.instant())) {
            throw new MissingSessionException();
        }
        return session;
    }

    private BffSessionEntity sessionForPrincipal(PrincipalContext principal) {
        BffSessionEntity session =
                sessionRepository.findById(principal.sessionId()).orElseThrow(MissingSessionException::new);
        if (!principal.kind().name().equals(session.getPrincipalKind())
                || !session.getIssuer().equals(principal.issuer())
                || !session.getSubject().equals(principal.subject())) {
            throw new MissingSessionException();
        }
        return session;
    }

    private BffSessionEntity sessionForHandle(String rawHandle) {
        byte[] handleHash = cryptoService.hmac("bff-session-handle", rawHandle.getBytes(StandardCharsets.US_ASCII));
        return sessionRepository.findByHandleHash(handleHash).orElseThrow(MissingSessionException::new);
    }

    private String csrfToken(BffSessionEntity session, String rawHandle) {
        String csrfToken = cryptoService.csrfToken(rawHandle);
        if (!java.security.MessageDigest.isEqual(
                session.getCsrfHash(),
                cryptoService.hmac("bff-csrf-verifier", csrfToken.getBytes(StandardCharsets.US_ASCII)))) {
            throw new MissingSessionException();
        }
        return csrfToken;
    }

    private static boolean logoutExpired(BffSessionEntity session, Instant now) {
        return !session.getAbsoluteExpiresAt().isAfter(now)
                || ("ACTIVE".equals(session.getStatus())
                        && !session.getIdleExpiresAt().isAfter(now));
    }

    private static PrincipalContext principal(BffSessionEntity session, Set<String> authorities) {
        return new PrincipalContext(
                session.getSessionId(),
                session.getIssuer(),
                session.getSubject(),
                PrincipalKind.valueOf(session.getPrincipalKind()),
                session.getAccountId(),
                session.getSecurityEpoch(),
                session.getAuthenticatedAt(),
                authorities);
    }

    private OidcTokenBundle tokens(BffSessionEntity session) {
        byte[] encodedTokens = cryptoService.decrypt(
                "bff-token-bundle", session.getEncryptionKeyId(), session.getTokenBundleCiphertext());
        return tokenBundleCodec.decode(encodedTokens);
    }

    private Instant min(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }
}
