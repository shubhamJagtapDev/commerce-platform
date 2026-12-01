package com.commerce.catalog.problem;

/** One rejected field. {@code field} is a path inside the draft and never contains the rejected value. */
public record Violation(String field, ViolationCode code) {}
