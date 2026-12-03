package com.sachingupta.contactnexus.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;

import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RabbitMQConfigTest {

    private final RabbitMQConfig config = new RabbitMQConfig();
    private final MessagingProperties props = new MessagingProperties("contactnexus.events", true);

    @Test
    void exchangeMatchesTheConsumersDeclaration() {
        TopicExchange exchange = config.eventsExchange(props);

        assertThat(exchange.getName()).isEqualTo("contactnexus.events");
        assertThat(exchange.isDurable()).isTrue();
        assertThat(exchange.isAutoDelete()).isFalse();
    }

    @Test
    void declaresTheTopologyAtStartup() throws Exception {
        RabbitAdmin admin = mock(RabbitAdmin.class);

        config.declareEventTopology(admin, props).run(new DefaultApplicationArguments());

        verify(admin).initialize();
    }

    @Test
    void brokerDownDoesNotStopStartup() {
        RabbitAdmin admin = mock(RabbitAdmin.class);
        doThrow(new AmqpConnectException(new ConnectException("Connection refused"))).when(admin).initialize();
        ApplicationRunner runner = config.declareEventTopology(admin, props);

        assertThatNoException().isThrownBy(() -> runner.run(new DefaultApplicationArguments()));
    }
}
