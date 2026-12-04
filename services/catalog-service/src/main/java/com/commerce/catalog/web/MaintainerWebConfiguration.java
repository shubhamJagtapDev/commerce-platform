package com.commerce.catalog.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class MaintainerWebConfiguration implements WebMvcConfigurer {
    private final MaintainerGrantInterceptor grantInterceptor;

    MaintainerWebConfiguration(MaintainerGrantInterceptor grantInterceptor) {
        this.grantInterceptor = grantInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(grantInterceptor).addPathPatterns(MaintainerGrantInterceptor.PATHS);
    }
}
