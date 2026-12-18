--liquibase formatted sql
--changeset vyshmarket:004-index-pending-payment-results
CREATE INDEX payment_result_outbox_pending_idx
    ON payment_result_outbox (created_at, event_id)
    WHERE published_at IS NULL;
