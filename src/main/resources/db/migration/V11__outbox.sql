-- V11: transactional outbox for domain events (contacts, interactions, ...).
--
-- A service method that changes business tables also inserts one row here, in
-- the same transaction, describing what happened. Debezium tails the WAL for
-- this table and publishes each insert to RabbitMQ (exchange
-- `contactnexus.events`, routing key = `type`). Nothing in this service reads
-- the table.
--
-- Rows can be deleted in the same transaction right after the insert: the
-- insert is already in the WAL, so Debezium still sees it, and its outbox
-- router ignores the delete. That keeps the table empty.
CREATE TABLE outbox (
    -- Event id. Consumers deduplicate on it (delivery is at-least-once).
    id              UUID         PRIMARY KEY,
    -- What the event is about: `contact`, `interaction`, ...
    aggregate_type  VARCHAR(255) NOT NULL,
    -- Id of that entity. Becomes the message key.
    aggregate_id    VARCHAR(255) NOT NULL,
    -- Dotted event type, used as the RabbitMQ routing key: `contact.created`,
    -- `contact.updated`, `interaction.logged`, ...
    type            VARCHAR(255) NOT NULL,
    -- The event body the consumer receives. A stable contract, not a row dump.
    payload         JSONB        NOT NULL,
    created_at      TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT now(),
    CONSTRAINT chk_outbox_type_dotted CHECK (type ~ '^[a-z]+(\.[a-z_]+)+$')
);
