package com.example.trading.wallet.config;

import com.example.trading.common.event.TopicNames;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.*;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaErrorConfig {
    @Bean
    CommonErrorHandler walletConsumerErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate) {
        return new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafkaTemplate, (record, ex) -> new TopicPartition(TopicNames.DEAD_LETTER, record.partition())), new FixedBackOff(1000L, 5L));
    }
}
