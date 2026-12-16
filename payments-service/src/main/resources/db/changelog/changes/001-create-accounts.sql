--liquibase formatted sql
--changeset vyshmarket:001-create-accounts
CREATE TABLE accounts (
    user_id UUID PRIMARY KEY,
    balance BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT accounts_balance_non_negative CHECK (balance >= 0)
);
