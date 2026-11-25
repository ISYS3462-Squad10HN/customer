FROM node:24-bookworm-slim AS dependencies

WORKDIR /app
COPY apps/web/package.json apps/web/package-lock.json ./
RUN --mount=type=cache,id=roomscanner-npm,target=/root/.npm npm ci
COPY apps/web/ ./

FROM dependencies AS dev
RUN chown -R node:node /app
USER node
CMD ["npm", "run", "dev", "--", "--host", "0.0.0.0", "--port", "8080", "--strictPort"]

FROM dependencies AS build
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.28-alpine
COPY infra/docker/web.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
