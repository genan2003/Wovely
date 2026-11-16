package com.wovely.media.events;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.common.events.MediaReady;

/** The media service owns the {@value MediaReady#EXCHANGE} exchange; consumers declare their own queues. */
@Configuration
public class MessagingConfig {

    @Bean
    TopicExchange mediaExchange() {
        return new TopicExchange(MediaReady.EXCHANGE, true, false);
    }

    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
