package com.example.trading.wallet.config;

import com.example.trading.common.event.TopicNames;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {
    @Bean
    NewTopic walletEventsTopic() {
        return TopicBuilder.name(TopicNames.WALLET_EVENTS).partitions(12).replicas(1).build();
    }
}
