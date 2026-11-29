package com.ecommerce.platform.product.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ProductClockConfiguration {

    @Bean
    Clock productClock() {
        return Clock.systemUTC();
    }
}
