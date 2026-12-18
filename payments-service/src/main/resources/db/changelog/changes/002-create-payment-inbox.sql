--liquibase formatted sql
--changeset vyshmarket:002-create-payment-inbox
CREATE TABLE payment_inbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE,
    user_id UUID NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at TIMESTAMPTZ
);

CREATE INDEX payment_inbox_pending_idx
    ON payment_inbox (received_at, event_id)
    WHERE processed_at IS NULL;
