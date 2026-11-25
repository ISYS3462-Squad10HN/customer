FROM nginxinc/nginx-unprivileged:1.28-alpine

ENV ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080 \
    NGINX_ENVSUBST_FILTER=^ROOMSCANNER_GATEWAY_ENDPOINT$
COPY infra/docker/web.conf /etc/nginx/templates/default.conf.template
COPY apps/web/dist /usr/share/nginx/html
