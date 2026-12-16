FROM node:24.24.0-bookworm-slim AS dependencies

WORKDIR /app
COPY apps/web/package.json apps/web/package-lock.json ./
RUN --mount=type=cache,id=roomscanner-npm,target=/root/.npm npm ci
COPY apps/web/ ./

FROM dependencies AS dev
RUN chown -R node:node /app
USER node
CMD ["npm", "run", "dev", "--", "--host", "0.0.0.0", "--port", "8080", "--strictPort"]

FROM dependencies AS build
ARG VITE_COMMERCE_DEMO=false
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.31-alpine
# The unprivileged image can lag Alpine security fixes; patch, then drop back to the nginx user.
USER root
RUN apk upgrade --no-cache
USER 101
ENV ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080 \
    NGINX_ENVSUBST_FILTER=^ROOMSCANNER_GATEWAY_ENDPOINT$
COPY infra/docker/web.conf /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
USER root
RUN chmod -R a+rX /usr/share/nginx/html
USER 101
