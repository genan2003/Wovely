package com.wovely.wovely.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.mongo.MongoLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;

/**
 * ShedLock on MongoDB (PLAN.md 10.3, ADR 0016): a {@code @SchedulerLock} job runs on one core instance at a time.
 * The lock lives in the {@code shedLock} collection and expires by itself if its holder dies.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT15M")
public class TimersConfig {

    @Bean
    LockProvider lockProvider(MongoTemplate mongo) {
        return new MongoLockProvider(mongo.getDb());
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
