FROM nginx:1.30.2-alpine

ENV ORDERS_UPSTREAM=orders-service:8082 \
    PAYMENTS_UPSTREAM=payments-service:8081 \
    NGINX_ENVSUBST_FILTER="^(ORDERS_UPSTREAM|PAYMENTS_UPSTREAM)$"

COPY default.conf.template /etc/nginx/templates/default.conf.template

EXPOSE 8080
