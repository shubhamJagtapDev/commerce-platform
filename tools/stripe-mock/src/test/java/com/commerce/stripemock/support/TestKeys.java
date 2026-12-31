package com.commerce.stripemock.support;

import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import org.junit.jupiter.api.TestInfo;

/** Makes the keys and labels of one test: {@code <test name>:<UUIDv7>} (spec.md, section 7.2). */
public final class TestKeys {

    private static final TimeBasedEpochGenerator UUID_V7 = Generators.timeBasedEpochGenerator();

    private final String testName;

    public TestKeys(TestInfo test) {
        this.testName = test.getTestMethod().orElseThrow().getName();
    }

    public String next() {
        return testName + ":" + UUID_V7.generate();
    }
}
