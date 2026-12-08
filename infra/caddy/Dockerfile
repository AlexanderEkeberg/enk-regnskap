# Bygg frontend
FROM node:22-alpine AS web
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

# Caddy med de ferdige filene
FROM caddy:2-alpine
# Siste sikkerhetsrettelser hentes hver gang bildet bygges uten mellomlager
RUN apk upgrade --no-cache
COPY infra/caddy/Caddyfile /etc/caddy/Caddyfile
COPY --from=web /web/dist /srv
