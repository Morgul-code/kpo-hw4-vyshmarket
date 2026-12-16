--liquibase formatted sql
--changeset vyshmarket:003-index-orders-by-user-and-date
CREATE INDEX orders_user_date_idx ON orders (user_id, created_at DESC, id DESC);
