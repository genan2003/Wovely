package com.wovely.notifications.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.thymeleaf.TemplateEngine;

import com.wovely.notifications.services.MailTemplates;

@Configuration
public class MailConfig {

    @Bean
    TemplateEngine mailTemplateEngine() {
        return MailTemplates.engine();
    }
}
