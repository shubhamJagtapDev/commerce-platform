package com.commerce.stripemock.control;

/** One refused value of a request. {@code code} is a {@link ViolationCode}. The value itself is never repeated. */
record Violation(String field, String code) {}
