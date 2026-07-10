package com.example.trading.order.config;

import com.example.trading.common.event.TopicNames;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {
    @Bean NewTopic orderCreated() { return TopicBuilder.name(TopicNames.ORDER_CREATED).partitions(12).replicas(1).build(); }
    @Bean NewTopic orderCancelled() { return TopicBuilder.name(TopicNames.ORDER_CANCELLED).partitions(12).replicas(1).build(); }
    @Bean NewTopic orderStatusUpdated() { return TopicBuilder.name(TopicNames.ORDER_STATUS_UPDATED).partitions(12).replicas(1).build(); }
    @Bean NewTopic tradeExecuted() { return TopicBuilder.name(TopicNames.TRADE_EXECUTED).partitions(12).replicas(1).build(); }
    @Bean NewTopic marketDataUpdated() { return TopicBuilder.name(TopicNames.MARKET_DATA_UPDATED).partitions(12).replicas(1).build(); }
    @Bean NewTopic deadLetter() { return TopicBuilder.name(TopicNames.DEAD_LETTER).partitions(12).replicas(1).build(); }
}
