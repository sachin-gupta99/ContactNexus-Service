package com.sachingupta.contactnexus.messaging;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * RabbitMQ topology this service owns ({@code app.messaging.*}).
 *
 * @param exchange          topic exchange domain events are published to (by
 *                          Debezium, from the outbox table); routing key = event type
 * @param declareOnStartup  open a broker connection at startup so the exchange
 *                          exists before Debezium publishes; {@code false} in tests
 */
@Validated
@ConfigurationProperties("app.messaging")
public record MessagingProperties(
        @NotBlank String exchange,
        boolean declareOnStartup) {
}
