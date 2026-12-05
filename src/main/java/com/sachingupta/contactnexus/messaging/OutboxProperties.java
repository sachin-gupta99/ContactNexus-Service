package com.sachingupta.contactnexus.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Outbox behaviour ({@code app.outbox.*}).
 *
 * @param deleteAfterInsert delete each outbox row in the same transaction right
 *                          after inserting it. Debezium reads the insert from the
 *                          WAL, so the row isn't needed and the table stays empty.
 *                          {@code false} in tests, which assert on the rows.
 * @param wakeUrl           Debezium Server's health URL, e.g.
 *                          {@code https://contactnexus-debezium.onrender.com/q/health}.
 *                          Called after a commit that wrote events, so a sleeping
 *                          free Render instance wakes and publishes them. Empty = off.
 * @param wakeInterval      at most one wake call per interval; Render keeps the
 *                          instance up for 15 minutes after the last request
 */
@ConfigurationProperties("app.outbox")
public record OutboxProperties(
        @DefaultValue("true") boolean deleteAfterInsert,
        @DefaultValue("") String wakeUrl,
        @DefaultValue("5m") Duration wakeInterval) {
}
