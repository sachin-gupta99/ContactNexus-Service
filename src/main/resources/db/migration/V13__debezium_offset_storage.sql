-- V13: where Debezium Server keeps its offsets (the WAL position it reached).
--
-- Debezium runs on a Render free instance: no persistent disk, restarted at
-- any time. So offsets live here instead of a local file. Same columns as
-- Debezium's default DDL for JdbcOffsetBackingStore; created here so the
-- replication role only needs SELECT/INSERT/DELETE, not CREATE on the schema.
-- Not part of the outbox publication, and not mapped by Hibernate.
-- https://debezium.io/documentation/reference/3.7/configuration/storage.html
CREATE TABLE debezium_offset_storage (
    id                 VARCHAR(36)   NOT NULL PRIMARY KEY,
    offset_key         VARCHAR(1255),
    offset_val         VARCHAR(1255),
    record_insert_ts   TIMESTAMP     NOT NULL,
    record_insert_seq  INTEGER       NOT NULL
);
