package com.coffeul.notification.infrastructure;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
class FcmDeliveryScheduling {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler fcmScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("fcm-delivery-");
        return scheduler;
    }
}
