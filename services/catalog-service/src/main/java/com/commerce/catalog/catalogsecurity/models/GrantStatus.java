package com.commerce.catalog.catalogsecurity.models;

/** Lifecycle of a maintainer grant. The names match the values stored in {@code catalog_maintainer_grant.status}. */
public enum GrantStatus {
    ACTIVE,
    REVOKED
}
