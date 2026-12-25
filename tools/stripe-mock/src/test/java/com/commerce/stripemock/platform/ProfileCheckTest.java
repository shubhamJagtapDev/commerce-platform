package com.commerce.stripemock.platform;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commerce.stripemock.StripeMockApplication;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;

class ProfileCheckTest {

    /** The start must stop before the database: this test sets none. */
    @ParameterizedTest(name = "profiles [{0}]")
    @ValueSource(strings = {"", "prod", "stg", "dev", "local,prod", "test,prd"})
    void anUnsafeProfileStopsTheStartAndNamesTheAllowedProfiles(String profiles) {
        SpringApplicationBuilder application = new SpringApplicationBuilder(StripeMockApplication.class);

        assertThatThrownBy(() -> application.run("--spring.profiles.active=" + profiles, "--server.port=0"))
                .hasStackTraceContaining("stripe-mock starts only with the profile local or test");
    }
}
