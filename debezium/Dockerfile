# Debezium Server with the ContactNexus outbox config baked in.
# The image runs from /debezium and loads config/application.yaml from there.
# All secrets come from environment variables (Render dashboard, compose).
FROM quay.io/debezium/server:3.7.1.Final

COPY application.yaml /debezium/config/application.yaml
