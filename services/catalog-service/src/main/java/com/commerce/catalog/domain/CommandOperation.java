package com.commerce.catalog.domain;

/** The kind of a maintainer command. Later commands add their own constant. */
public enum CommandOperation {
    CREATE_DRAFT,
    REPLACE_DRAFT,
    PUBLISH,
    WITHDRAW_VARIANT,
    DISCARD
}
