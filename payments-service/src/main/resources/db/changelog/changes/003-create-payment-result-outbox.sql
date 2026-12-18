--liquibase formatted sql
--changeset vyshmarket:003-create-payment-result-outbox
CREATE TABLE payment_result_outbox (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL UNIQUE REFERENCES payment_inbox (order_id),
    user_id UUID NOT NULL,
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('SUCCEEDED', 'DECLINED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ
);
