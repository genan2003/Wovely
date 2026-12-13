package com.wovely.payments.messaging;

import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.common.events.OrderInstructions;

@Configuration
public class MessagingConfig {

    @Bean
    Declarables settlementQueue() {
        return OrderInstructions.settlements();
    }

    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
