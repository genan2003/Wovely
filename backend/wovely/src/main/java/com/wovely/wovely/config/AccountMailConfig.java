package com.wovely.wovely.config;

import java.util.concurrent.Executor;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Runs forgot-password lookups and emails off the request thread (PLAN.md 9.1: no timing difference). */
@Configuration
public class AccountMailConfig {

    @Bean(name = "accountMailExecutor")
    Executor accountMailExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("account-mail-");
        executor.initialize();
        return executor;
    }
}
