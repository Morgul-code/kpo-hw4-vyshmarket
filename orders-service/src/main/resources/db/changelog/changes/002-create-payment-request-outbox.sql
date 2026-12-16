--liquibase formatted sql
--changeset vyshmarket:002-create-payment-request-outbox
CREATE TABLE payment_request_outbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES orders (id),
    user_id UUID NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ
);
