package com.commerce.stripemock.control;

/**
 * Why a value was refused (api.md, section 6.3). Texts and not an enum, because an annotation takes only a constant:
 * each Bean Validation message of this package is one of them.
 */
final class ViolationCode {

    /** A member is missing. */
    static final String REQUIRED = "REQUIRED";

    /** A value is out of range or has a bad form. */
    static final String INVALID = "INVALID";

    /** The body has no such member. */
    static final String UNKNOWN = "UNKNOWN";

    /** The member exists, but not for this action type or operation. */
    static final String NOT_ALLOWED = "NOT_ALLOWED";

    private ViolationCode() {}
}
