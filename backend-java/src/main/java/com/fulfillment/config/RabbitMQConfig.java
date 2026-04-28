package com.fulfillment.config;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    public static final String ORDER_EXCHANGE = "order.exchange";
    public static final String ORDER_CREATED_QUEUE = "order.created.queue";
    public static final String ORDER_CREATED_ROUTING_KEY = "order.created";

    public static final String INVENTORY_EXCHANGE = "inventory.exchange";
    public static final String INVENTORY_DEDUCT_QUEUE = "inventory.deduct.queue";
    public static final String INVENTORY_RELEASE_QUEUE = "inventory.release.queue";

    public static final String EXCEPTION_EXCHANGE = "exception.exchange";
    public static final String EXCEPTION_CREATED_QUEUE = "exception.created.queue";
    public static final String EXCEPTION_CREATED_ROUTING_KEY = "exception.created";

    public static final String DEAD_LETTER_EXCHANGE = "dead.letter.exchange";
    public static final String DEAD_LETTER_QUEUE = "dead.letter.queue";

    @Bean
    public MessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate rabbitTemplate = new RabbitTemplate(connectionFactory);
        rabbitTemplate.setMessageConverter(messageConverter());
        return rabbitTemplate;
    }

    @Bean
    public DirectExchange orderExchange() {
        return new DirectExchange(ORDER_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange inventoryExchange() {
        return new DirectExchange(INVENTORY_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange exceptionExchange() {
        return new DirectExchange(EXCEPTION_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue orderCreatedQueue() {
        return QueueBuilder.durable(ORDER_CREATED_QUEUE)
                .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", "dead.letter")
                .build();
    }

    @Bean
    public Queue inventoryDeductQueue() {
        return QueueBuilder.durable(INVENTORY_DEDUCT_QUEUE)
                .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
                .build();
    }

    @Bean
    public Queue inventoryReleaseQueue() {
        return QueueBuilder.durable(INVENTORY_RELEASE_QUEUE)
                .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
                .build();
    }

    @Bean
    public Queue exceptionCreatedQueue() {
        return QueueBuilder.durable(EXCEPTION_CREATED_QUEUE)
                .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
                .build();
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding orderCreatedBinding() {
        return BindingBuilder.bind(orderCreatedQueue())
                .to(orderExchange())
                .with(ORDER_CREATED_ROUTING_KEY);
    }

    @Bean
    public Binding inventoryDeductBinding() {
        return BindingBuilder.bind(inventoryDeductQueue())
                .to(inventoryExchange())
                .with("inventory.deduct");
    }

    @Bean
    public Binding inventoryReleaseBinding() {
        return BindingBuilder.bind(inventoryReleaseQueue())
                .to(inventoryExchange())
                .with("inventory.release");
    }

    @Bean
    public Binding exceptionCreatedBinding() {
        return BindingBuilder.bind(exceptionCreatedQueue())
                .to(exceptionExchange())
                .with(EXCEPTION_CREATED_ROUTING_KEY);
    }

    @Bean
    public Binding deadLetterBinding() {
        return BindingBuilder.bind(deadLetterQueue())
                .to(deadLetterExchange())
                .with("dead.letter");
    }
}
