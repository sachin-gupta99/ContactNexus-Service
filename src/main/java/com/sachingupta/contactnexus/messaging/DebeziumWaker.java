package com.sachingupta.contactnexus.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Wakes Debezium Server after events were committed, so a sleeping Render free
 * instance publishes them within about a minute instead of at its next scheduled
 * wake. Fire-and-forget: the request runs asynchronously, its result is ignored,
 * and at most one is sent per {@code app.outbox.wake-interval}. Events are safe
 * in the WAL either way; this only shortens the delay.
 */
@Slf4j
@Component
public class DebeziumWaker {

    private final URI url;
    private final Duration interval;
    private final HttpClient http;
    private final Clock clock;
    private final AtomicReference<Instant> lastWake = new AtomicReference<>(Instant.MIN);

    @Autowired
    public DebeziumWaker(OutboxProperties props) {
        this(props, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), Clock.systemUTC());
    }

    DebeziumWaker(OutboxProperties props, HttpClient http, Clock clock) {
        this.url = props.wakeUrl() == null || props.wakeUrl().isBlank() ? null : URI.create(props.wakeUrl().trim());
        this.interval = props.wakeInterval();
        this.http = http;
        this.clock = clock;
    }

    /** Returns whether a request was sent (false when off or called again too soon). */
    public boolean wake() {
        if (url == null) return false;
        Instant now = clock.instant();
        Instant previous = lastWake.get();
        if (now.isBefore(previous.plus(interval)) || !lastWake.compareAndSet(previous, now)) {
            return false;
        }
        // A cold start takes about a minute; Render holds the request meanwhile.
        HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(3)).GET().build();
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .whenComplete((response, error) -> {
                    if (error != null) {
                        log.warn("Waking Debezium at {} failed: {}", url, error.toString());
                    } else {
                        log.debug("Woke Debezium: HTTP {}", response.statusCode());
                    }
                });
        return true;
    }
}
