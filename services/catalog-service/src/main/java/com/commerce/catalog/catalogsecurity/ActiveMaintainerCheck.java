package com.commerce.catalog.catalogsecurity;

import com.commerce.catalog.catalogsecurity.exceptions.CatalogAuthorizationException;
import com.commerce.catalog.catalogsecurity.models.GrantStatus;
import com.commerce.catalog.catalogsecurity.repositories.CatalogMaintainerGrantRepository;
import org.springframework.stereotype.Component;

/** Checks the active maintainer grant for read operations. Commands lock the grant instead. */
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
}
