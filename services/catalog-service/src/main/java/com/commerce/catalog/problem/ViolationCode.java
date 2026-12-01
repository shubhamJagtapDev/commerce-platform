package com.commerce.catalog.problem;

/** Why a field was rejected. The names are part of the API contract. */
public enum ViolationCode {
    /** A value is missing. */
    REQUIRED,
    /** Text is empty after trimming. */
    BLANK,
    /** Text has too many characters, or a long description has too many stored bytes. */
    TOO_LONG,
    /** A list has too many elements. */
    TOO_MANY,
    /** A value must be unique, but an earlier element has it. */
    DUPLICATE,
    /** A value has the wrong format or is outside its range. */
    INVALID,
    /** An ID is well formed, but no such category or brand exists. */
    UNKNOWN,
    /** A variant does not have one option value for each option name. */
    COUNT_MISMATCH
}
