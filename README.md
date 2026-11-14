# Purra & Pour

A single-page pixel-art café with collectible pet baristas and a connected admin workspace.

## Project folders

```text
frontend/
  cafe/                    React customer and admin application
backend/
  coffee-api/              Java / Spring Boot business API and SQL migrations
  auth-gateway/            Node / Express authentication and request gateway
shared/
  api-spec/                OpenAPI source of truth and client generation
  api-client-react/        Generated React API client and request helpers
  api-zod/                 Generated request/response validators
  db/                      Shared database tooling
design/
  canvas/                  Isolated interactive design prototypes
scripts/                   Migration, role-management and verification tools
artifacts/                 Managed preview metadata and production build outputs
attached_assets/           Uploaded reference artwork and source assets
```

**The business backend is Java.** Spring Boot owns orders, menu, queue priority, analytics, shop settings, database writes and SSE events. The small TypeScript gateway verifies Clerk sessions and guest cookies and forwards trusted requests to the private Java service; it is not a second implementation of the coffee-shop business logic.

Customer and admin pages live in the same frontend application. Canvas prototypes are separate from that live application.

## Request flow

```text
React frontend → authentication gateway → Spring Boot → PostgreSQL
                                           ↓
                              outbox / RabbitMQ → SSE → React
```

Without RabbitMQ, only the explicitly configured single-process practice transport is available. Payments and a Railway production deployment are not configured.

## Development

Use the existing managed workflows to run the storefront, API server and Canvas. Package names remain unchanged even though their source folders moved.

```sh
pnpm install --frozen-lockfile
pnpm run typecheck
pnpm --filter @workspace/api-spec run codegen
pnpm --filter @workspace/api-server run build
node --experimental-strip-types --test frontend/cafe/tests/*.test.mjs
node --experimental-strip-types --test design/canvas/tests/*.test.mjs
```

The API build compiles both Spring Boot and the authentication gateway. The API start command launches the gateway and its private JVM together.

`artifacts/` deliberately retains registered preview metadata and generated production outputs, so existing preview addresses and production entry points do not change. Edit application code in the folders above, not in generated output. Saved Canvas component references retain compatibility links from the old source paths.

See [backend setup](backend/coffee-api/README.md), [admin operations](backend/coffee-api/ADMIN_OPERATIONS.md), and [project instructions](replit.md).
