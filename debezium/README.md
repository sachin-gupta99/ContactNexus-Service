# Debezium: outbox → RabbitMQ

[Debezium Server](https://debezium.io/documentation/reference/3.7/operations/debezium-server.html) (`quay.io/debezium/server:3.7.1.Final`) reads inserts into `public.outbox` from the Neon WAL and publishes each one to RabbitMQ. No Kafka.

```
ContactNexus-Service ──txn──▶ Neon: contacts/interactions + outbox
                                  │ WAL (pgoutput, slot contactnexus_outbox,
                                  │      publication contactnexus_outbox: outbox inserts only)
                                  ▼
                        Debezium Server + Outbox Event Router
                                  │ AMQP, publisher confirms
                                  ▼
                contactnexus.events (topic), routing key = outbox.type
                                  │ contact.#, interaction.#
                                  ▼
                    ai.contact-changes ──▶ ContactNexus-AI
```

## Message

One outbox row becomes one message. The body matches `ContactEvent` in ContactNexus-AI:

```json
{
  "eventId": "6f1c2a4e-9d1b-4c6a-8f0e-2b7d5e3a1c90",
  "eventType": "contact.updated",
  "aggregateType": "contact",
  "aggregateId": "42",
  "occurredAt": "2026-12-03T10:15:30.123456Z",
  "payload": { "contactId": 42, "ownerId": 7 }
}
```

- The routing key is `outbox.type`. The exchange is `contactnexus.events`, which ContactNexus-Service declares at startup. The event id is also sent as the `id` header.
- Delivery is **at-least-once**: offsets are committed only after RabbitMQ confirms. Consumers deduplicate on `eventId`.
- Deletes of outbox rows are not events, so the app may delete each row in the same transaction as the insert.

## Neon setup (once)

1. **Enable logical replication.** Console → project → Settings → Logical replication. This is **permanent** and restarts the project's computes. Check it with `SHOW wal_level;`, which should return `logical`.
2. **Publication.** Flyway creates `contactnexus_outbox` (`V12__outbox_publication.sql`) as the table owner. There is nothing to do by hand.
3. **Replication role.** Create it in the Console (or the CLI/API), e.g. `debezium`. Roles created that way are in `neon_superuser`, so they have `REPLICATION`. A role created with SQL does not. Then give it read access to the outbox, running this as the table owner:
   ```sql
   GRANT USAGE ON SCHEMA public TO debezium;
   GRANT SELECT ON public.outbox TO debezium;
   ```
4. **Slot.** Debezium creates `contactnexus_outbox` on first start.

[Neon logical replication docs](https://neon.com/docs/guides/logical-replication-neon) · [Debezium Postgres connector](https://debezium.io/documentation/reference/3.7/connectors/postgresql.html)

## Environment

| Variable | Example | Notes |
| --- | --- | --- |
| `DB_HOST` | `ep-xxx-123456.ap-southeast-1.aws.neon.tech` | **Direct** host. Not `-pooler`: PgBouncer can't do replication |
| `DB_PORT` / `DB_NAME` | `5432` / `neondb` | Defaults shown |
| `DB_USER` / `DB_PASSWORD` | `debezium` / … | The replication role |
| `DB_SSLMODE` | `require` | Default |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `xxx.rmq.cloudamqp.com` / `5671` | TLS port by default |
| `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD` / `RABBITMQ_VHOST` | from the `amqps://user:pass@host/vhost` URI | |
| `RABBITMQ_SSL` | `true` | Default; `false` only for a local broker |
| `HEARTBEAT_INTERVAL_MS` | `60000` | Default |

## Run locally

```bash
docker compose -f debezium/docker-compose.yml up -d     # postgres (wal_level=logical), rabbitmq, debezium

# ContactNexus-Service: Flyway creates outbox + publication, and the app declares the exchange
DB_URL=jdbc:postgresql://localhost:5432/contactnexus DB_USERNAME=contactnexus DB_PASSWORD=contactnexus \
  mvn spring-boot:run

# ContactNexus-AI: declares and consumes ai.contact-changes
SPRING_CLOUD_AWS_PARAMETERSTORE_ENABLED=false GROQ_API_KEY=dummy ./mvnw spring-boot:run
```

Debezium restarts until the publication and exchange exist. Then, from the compose folder:

```bash
docker compose -f debezium/docker-compose.yml exec postgres psql -U contactnexus -c \
  "INSERT INTO outbox (id, aggregate_type, aggregate_id, type, payload)
   VALUES (gen_random_uuid(), 'contact', '42', 'contact.created', '{\"contactId\":42}')"
```

ContactNexus-AI then logs `Received contact.created for contact 42 (event …)`. The RabbitMQ UI is at http://localhost:15672 (guest/guest).

## Operating it

- **Run one instance only.** A replication slot has a single reader, so don't scale Debezium horizontally.
- **Offsets live in `/debezium/data/offsets.dat`.** Put that directory on a persistent volume. If the offsets are lost, the slot still holds the confirmed position, so the worst case is some re-delivery.
- **Neon removes a slot that makes no progress for about 40 hours.** If Debezium is down that long, the slot is dropped and outbox inserts made in the meantime are not published. Monitor it, and after an outage check `SELECT * FROM pg_replication_slots;`. `lsn.flush.mode=connector` plus heartbeats keep a running connector's slot moving.
- **No scale-to-zero.** A connected replication client keeps the Neon compute awake, so budget for an always-on compute.
- **Branch restore deletes the branch's slots.** After a restore, restart Debezium so it recreates the slot. Events written between the restore and the restart are not published.
- **Neon IP Allow.** If it's on, allow the egress IP of wherever Debezium runs.
