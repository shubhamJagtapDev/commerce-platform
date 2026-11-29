package com.commerce.identityaccess.edgegateway;

import org.springframework.http.HttpStatus;

public final class GatewayRequestRejectedException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public GatewayRequestRejectedException(HttpStatus status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }

    public GatewayRequestRejectedException(HttpStatus status, String code, Throwable cause) {
        super(code, cause);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
