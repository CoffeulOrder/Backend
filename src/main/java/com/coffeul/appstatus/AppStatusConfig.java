package com.coffeul.appstatus;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** appstatus 모듈 설정. coffeul.app.* 바인딩. */
@Configuration
@EnableConfigurationProperties(AppStatusProperties.class)
class AppStatusConfig {
}
