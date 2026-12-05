package com.sachingupta.contactnexus.messaging;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DebeziumWakerTest {

    private static final Instant T0 = Instant.parse("2026-12-05T10:00:00Z");

    private final HttpClient http = mock(HttpClient.class);

    @SuppressWarnings("unchecked")
    private DebeziumWaker waker(String url, Clock clock) {
        when(http.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(new CompletableFuture<>());
        return new DebeziumWaker(new OutboxProperties(true, url, Duration.ofMinutes(5)), http, clock);
    }

    @Test
    void doesNothingWithoutAUrl() {
        assertThat(waker("", Clock.fixed(T0, ZoneOffset.UTC)).wake()).isFalse();
        verifyNoInteractions(http);
    }

    @Test
    @SuppressWarnings("unchecked")
    void callsTheHealthUrlAtMostOncePerInterval() {
        MutableClock clock = new MutableClock(T0);
        DebeziumWaker waker = waker("https://dbz.example.com/q/health", clock);

        assertThat(waker.wake()).isTrue();
        clock.now = T0.plus(Duration.ofMinutes(4));
        assertThat(waker.wake()).isFalse();
        clock.now = T0.plus(Duration.ofMinutes(5));
        assertThat(waker.wake()).isTrue();

        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(2)).sendAsync(request.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(request.getValue().uri()).isEqualTo(URI.create("https://dbz.example.com/q/health"));
        assertThat(request.getValue().method()).isEqualTo("GET");
    }

    private static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
