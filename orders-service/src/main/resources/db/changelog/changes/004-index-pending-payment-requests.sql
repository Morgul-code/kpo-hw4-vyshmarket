--liquibase formatted sql
--changeset vyshmarket:004-index-pending-payment-requests
CREATE INDEX payment_request_outbox_pending_idx
    ON payment_request_outbox (created_at, event_id)
    WHERE published_at IS NULL;
