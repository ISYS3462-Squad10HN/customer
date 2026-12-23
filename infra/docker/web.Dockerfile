FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e
# The unprivileged image can lag Alpine security fixes; patch, then drop back to the nginx user.
USER root
RUN apk upgrade --no-cache
USER 101

ENV ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080 \
    NGINX_ENVSUBST_FILTER=^ROOMSCANNER_GATEWAY_ENDPOINT$
COPY infra/docker/web.conf /etc/nginx/templates/default.conf.template
COPY apps/web/dist /usr/share/nginx/html
USER root
RUN chmod -R a+rX /usr/share/nginx/html
USER 101
