package com.commerce.catalog.problem;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProblemCodeTest {
    @Test
    void typeIsTheLowercaseHyphenatedCode() {
        assertThat(ProblemCode.IDEMPOTENCY_CONFLICT.type()).hasToString("urn:commerce:problem:idempotency-conflict");
        assertThat(ProblemCode.INVALID_REQUEST.type()).hasToString("urn:commerce:problem:invalid-request");
    }

    @Test
    void everyCodeHasAStatusAndATitle() {
        for (ProblemCode code : ProblemCode.values()) {
            assertThat(code.status().isError()).isTrue();
            assertThat(code.title()).isNotBlank();
        }
    }
}
