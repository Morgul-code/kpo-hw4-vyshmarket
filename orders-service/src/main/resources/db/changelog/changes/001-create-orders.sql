--liquibase formatted sql
--changeset vyshmarket:001-create-orders
CREATE TABLE orders (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    amount BIGINT NOT NULL,
    description VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'NEW',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT orders_amount_positive CHECK (amount > 0),
    CONSTRAINT orders_status_valid CHECK (status IN ('NEW', 'FINISHED', 'CANCELLED'))
);
