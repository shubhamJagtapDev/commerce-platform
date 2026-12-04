package com.commerce.catalog.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 of one request: its method, path, and exact body bytes. A retry must have the same hash. */
public final class RequestHash {
    private final byte[] sha256;

    private RequestHash(byte[] sha256) {
        this.sha256 = sha256;
    }

    public static RequestHash of(String method, String path, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // A method and a path contain no line break, so the three parts cannot run into each other.
            digest.update((method + "\n" + path + "\n").getBytes(StandardCharsets.UTF_8));
            return new RequestHash(digest.digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java platform has SHA-256", exception);
        }
    }

    public byte[] bytes() {
        return sha256.clone();
    }
}
