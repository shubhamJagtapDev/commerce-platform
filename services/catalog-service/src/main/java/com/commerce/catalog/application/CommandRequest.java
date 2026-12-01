package com.commerce.catalog.application;

import com.commerce.catalog.domain.RequestHash;

/** Who sends a command, and which request it is. */
public record CommandRequest(String issuer, String subject, String idempotencyKey, RequestHash requestHash) {}
