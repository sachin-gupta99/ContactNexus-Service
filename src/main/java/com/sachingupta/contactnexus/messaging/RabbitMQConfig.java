package com.sachingupta.contactnexus.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The exchange side of the ContactNexus event topology. This service owns the
 * exchange; consumers (ContactNexus-AI, ...) own their queues and bindings.
 *
 * <pre>
 * outbox table --WAL--> Debezium --routing key = outbox.type--> contactnexus.events (topic)
 *                                                                  |-- contact.#     --> ai.contact-changes
 *                                                                  '-- interaction.# --> ai.contact-changes
 * </pre>
 *
 * The connection is Spring Boot's auto-configuration ({@code spring.rabbitmq.addresses}).
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({MessagingProperties.class, OutboxProperties.class})
public class RabbitMQConfig {

    /** Must match the consumers' declaration exactly (topic, durable, not auto-delete). */
    @Bean
    TopicExchange eventsExchange(MessagingProperties props) {
        return ExchangeBuilder.topicExchange(props.exchange()).durable(true).build();
    }

    /**
     * The admin (a RabbitAdmin) declares beans like {@link #eventsExchange} only when a
     * connection opens, normally on the first publish. This service never
     * publishes (Debezium does), so declare explicitly at startup.
     *
     * <p>A broker that is down must not stop the API from starting: log and move
     * on. The exchange is durable, so this only matters on a brand-new broker,
     * and the consumers declare the same exchange too.
     *
     * <p>Injected as {@link AmqpAdmin}: that is the type Boot's auto-configured
     * bean is registered under, so asking for RabbitAdmin finds no bean.
     */
    @Bean
    @ConditionalOnProperty(name = "app.messaging.declare-on-startup", havingValue = "true", matchIfMissing = true)
    ApplicationRunner declareEventTopology(AmqpAdmin amqpAdmin, MessagingProperties props) {
        return args -> {
            try {
                amqpAdmin.initialize();
                log.info("Declared RabbitMQ exchange '{}'", props.exchange());
            } catch (AmqpException e) {
                log.warn("Could not declare RabbitMQ exchange '{}' at startup: {}", props.exchange(), e.getMessage());
            }
        };
    }
}
