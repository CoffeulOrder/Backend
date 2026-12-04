package com.coffeul.notification.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "coffeul.notification.apns.enabled", havingValue = "true")
class ApnsScheduling {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler apnsScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("apns-delivery-");
        return scheduler;
    }
}
