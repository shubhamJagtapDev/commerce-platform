package com.commerce.stripemock.stripeapi;

import com.commerce.stripemock.platform.StripeIds;
import com.commerce.stripemock.platform.StripeMockProperties;
import java.time.Clock;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class StripeApiConfiguration implements WebMvcConfigurer {

    @Bean
    FilterRegistrationBean<StripeHeadersFilter> stripeHeadersFilter(StripeIds ids, Clock clock) {
        var registration = new FilterRegistrationBean<>(new StripeHeadersFilter(ids, clock));
        registration.addUrlPatterns("/v1/*");
        registration.setOrder(1);
        return registration;
    }

    @Bean
    FilterRegistrationBean<StripeApiAuthFilter> stripeApiAuthFilter(
            StripeMockProperties properties, StripeReplies replies) {
        var registration = new FilterRegistrationBean<>(new StripeApiAuthFilter(properties, replies));
        registration.addUrlPatterns("/v1/*");
        registration.setOrder(2);
        return registration;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new StripeFormResolver());
    }
}
