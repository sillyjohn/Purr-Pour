# syntax=docker/dockerfile:1

FROM maven:3.9.9-eclipse-temurin-17 AS java-build
WORKDIR /build/backend/coffee-api
COPY backend/coffee-api/pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY backend/coffee-api/src ./src
RUN mvn -B -q -DskipTests package

FROM node:24-bookworm-slim AS node-build
WORKDIR /app
RUN corepack enable && corepack prepare pnpm@10.26.1 --activate
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml tsconfig.base.json tsconfig.json ./
COPY backend/auth-gateway/package.json backend/auth-gateway/
COPY frontend/cafe/package.json frontend/cafe/
COPY design/canvas/package.json design/canvas/
COPY scripts/package.json scripts/
COPY shared/api-client-react/package.json shared/api-client-react/
COPY shared/api-spec/package.json shared/api-spec/
COPY shared/api-zod/package.json shared/api-zod/
COPY shared/db/package.json shared/db/
RUN pnpm install --frozen-lockfile --filter @workspace/api-server...
COPY shared/api-zod shared/api-zod
COPY shared/db shared/db
COPY backend/auth-gateway backend/auth-gateway
RUN node backend/auth-gateway/build.mjs

FROM node:24-bookworm-slim AS runtime
WORKDIR /app
RUN apt-get update \
  && apt-get install -y --no-install-recommends openjdk-17-jre-headless postgresql-client ca-certificates \
  && rm -rf /var/lib/apt/lists/*
ENV NODE_ENV=production
ENV COFFEE_JVM_XMS=48m
ENV COFFEE_JVM_XMX=192m
ENV COFFEE_JVM_OPTS="-XX:MaxMetaspaceSize=96m -XX:+UseSerialGC"
COPY --from=node-build /app/artifacts/api-server/dist ./artifacts/api-server/dist
COPY --from=java-build /build/backend/coffee-api/target/coffee-api-1.0.0.jar ./backend/coffee-api/target/coffee-api-1.0.0.jar
COPY backend/coffee-api/src/main/resources/schema.sql ./backend/coffee-api/src/main/resources/schema.sql
COPY backend/coffee-api/src/main/resources/migrations ./backend/coffee-api/src/main/resources/migrations
COPY scripts/init-railway-db.sh ./scripts/init-railway-db.sh
EXPOSE 8080
CMD ["node", "--enable-source-maps", "artifacts/api-server/dist/index.mjs"]
