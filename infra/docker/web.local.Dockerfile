FROM node:26.15.1-bookworm-slim@sha256:91800df00693b328158b9ed5ed77eb28d63afdba500fed37789eed57dc17e214 AS dependencies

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
ARG VITE_PRIVATE_REVIEWS=false
ARG VITE_LOCAL_ROOM_MEDIA_SCOPE
ARG VITE_PMS_ROOM_MEDIA_ORIGINS
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.31-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e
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
