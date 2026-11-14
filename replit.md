# Purra & Pour

A single-page, pixel-art coffee shop where interactive pet baristas accompany guest ordering and announce order status.

## Run & Operate

- Start the managed `artifacts/api-server: API Server` workflow — runs the authentication gateway and private Java API
- `pnpm --filter @workspace/purr-and-pour run dev` — run the storefront through its managed workflow
- `pnpm run typecheck` — full typecheck across all packages
- `pnpm run build` — typecheck + build all packages
- `pnpm --filter @workspace/api-spec run codegen` — regenerate API hooks and Zod schemas from the OpenAPI spec
- `pnpm --filter @workspace/db run push` — push DB schema changes (dev only)
- Required env: `DATABASE_URL` — Postgres connection string

## Stack

- pnpm workspaces, Node.js 24, TypeScript 5.9
- API business logic: Java 17+ / Spring Boot, PostgreSQL/JDBC
- Authentication edge: Express 5 with Replit-managed Clerk, private loopback forwarding to Spring
- DB: PostgreSQL (schema explicitly initialized in development)
- Validation: Zod 3 for generated TypeScript contracts, Jakarta validation for the Java API
- API codegen: Orval (from OpenAPI spec)
- Build: Maven for Java, esbuild (ESM bundle) for the gateway, Vite for React

## Where things live

- `frontend/cafe` — public interactive storefront and real admin interface
- `backend/coffee-api` — Spring Boot domain backend, SQL schema, and operational documentation
- `backend/auth-gateway` — Clerk/auth edge and private JVM launcher
- `shared/api-spec/openapi.yaml` — API source of truth
- `shared/api-client-react`, `shared/api-zod`, `shared/db` — shared workspace libraries
- `design/canvas` — isolated Canvas prototypes
- `artifacts/*/.replit-artifact` — managed preview metadata; build outputs stay under `artifacts/*/dist` to preserve registered production paths
- `artifacts/mockup-sandbox/src` and `public` are compatibility symlinks for saved Canvas references; edit their real files in `design/canvas`

## Architecture decisions

- Keep the Node auth edge rather than replacing the requested Java business backend: it preserves the canonical managed Clerk browser/proxy setup while Spring owns all coffee-shop behavior.
- The user explicitly chose to keep the authentication gateway when separating frontend and backend. This is a source-folder reorganization, not an authentication migration.
- Never make the first registering customer an administrator. Privileged roles require an explicit, owner-authorized grant to a verified account.
- Practice mode is deliberate while Stripe and RabbitMQ are not connected. Do not represent practice orders as purchases, award them loyalty, or show fake payment/wallet controls.
- The navbar Diagram map demonstrates real practice orders with automatic progression to Complete (ready for pickup). This automation applies only to orders created through the diagram, never normal practice orders. Replay is visualization only, not order resubmission.
- The user approved a first Replit release as a practice site on one server. Keep local event transport single-instance; do not enable multiple replicas until RabbitMQ is connected. Railway remains a possible later target.
- `/admin/*` uses real Clerk sign-in, server-returned admin role and live Java/PostgreSQL operations. Canvas credentials and role controls never grant app access.

## Product

Guest ordering, customizable menu/cart, pet preview and interaction, server-owned milestone eligibility, persisted preferences, SSE order tracking, role-protected staff queue and admin menu editing.

## User preferences

- US coffee shop. Pets unlock through loyalty milestones; incoming orders are managed by staff inside this app rather than an existing POS.
- Admin order requirements: four statuses, Placed, In progress, Complete, and Cancelled. Complete means ready for pickup, not collected. Customers may cancel only their own placed orders; admins may change an order to any status. Queue scheduling means manual priority ordering only, not preparation times or pickup slots.
- Single-page consumer experience; settings and checkout use stylized chalkboard side drawers. Most graphics should be pixelized, based on the supplied coffee-counter art and Piskel animations.
- The main page must not scroll: scale the café scene to the viewport on desktop, iPhones, and mainstream phones, with the coffee station and barista anchored bottom-center and the coffee menu above them.
- Preserve the current fonts, pixel button designs, icons, and chalkboard side-drawer styling; the user explicitly approved these.
- Match the supplied concept closely: white/light-gray background, a centered hanging silver lamp with pixel-art edges and 2.5D shading matching the coffee-station artwork, and wooden menu slats. Keep chalkboard styling for side drawers.
- Use the supplied coffee-station artwork for the fixed bottom-centered counter, extending its wooden floor to both sides. Preserve the artwork's 2.5D perspective rather than a flat front-view counter.
- The user chose painted pixel lettering for the wall greeting: "Welcome [user name]" with "hairy stranger" when no username is available, positioned higher on the wall. The barista, not the wall lettering, should say "What can meow do for you today?" in its speech bubble.
- User requested Java/Spring Boot with Railway as the eventual backend deployment target, RabbitMQ + SSE order updates, account-optional ordering with contact details, role-based access and admin editing on the same page, and Stripe with Apple Pay/Google Pay where supported.

## Gotchas

- Java port is private and authenticated by the Node edge. Never expose it directly or trust browser-supplied identity headers.
- A Railway deployment, Stripe payment integration, RabbitMQ connection, guest email-claim flow, and outbound notifications are not configured. See the backend README for honest capability boundaries.
- Managed workflows inject the correct service ports; root API start also launches the private JVM.

## Pointers

- See the `pnpm-workspace` skill for workspace structure, TypeScript setup, and package details
- Admin routes: `/admin` opens `/admin/orders`; sections are `/queue`, `/menu`, `/analytics`, `/customer`, and `/structure` under `/admin`. `/auth/continue` routes admins into the workspace after sign-in; other roles return to the café.
- `backend/coffee-api/ADMIN_OPERATIONS.md` documents live operations, snapshot reconnect, development migrations, checks and infrastructure boundaries. `frontend/cafe/src/components/admin-preview` now contains the graduated live UI; sample data remains only on the canvas.
- Shop analytics uses owner-confirmed US Pacific time (`SHOP_TIMEZONE=America/Los_Angeles`).
- `scripts/post-merge.sh` applies versioned development-only coffee migrations; never run schema migration at application startup or in a production build hook.
