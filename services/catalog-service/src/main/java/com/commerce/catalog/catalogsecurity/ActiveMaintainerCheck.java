package com.commerce.catalog.catalogsecurity;

import com.commerce.catalog.catalogsecurity.exceptions.CatalogAuthorizationException;
import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import com.commerce.catalog.catalogsecurity.repositories.CatalogMaintainerGrantRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Checks the active maintainer grant. Every maintenance request is checked first, and a command also locks the grant
 * in its transaction.
 */
@Component
public class ActiveMaintainerCheck {
    private final CatalogMaintainerGrantRepository grants;

    ActiveMaintainerCheck(CatalogMaintainerGrantRepository grants) {
        this.grants = grants;
    }

    public void requireActive(String issuer, String subject) {
        if (!grants.existsByIssuerAndSubjectAndStatus(issuer, subject, GrantStatus.ACTIVE)) {
            throw new CatalogAuthorizationException();
        }
    }

    /** Locks the active grant until the current transaction ends, and returns its ID. */
    public UUID lockActive(String issuer, String subject) {
        return grants.lockActive(issuer, subject)
                .orElseThrow(CatalogAuthorizationException::new)
                .getId();
    }
}
