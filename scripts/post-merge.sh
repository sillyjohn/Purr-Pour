#!/bin/bash
set -euo pipefail
pnpm install --frozen-lockfile
pnpm --filter @workspace/scripts exec tsx src/migrate-coffee-dev.ts
pnpm run typecheck:libs
pnpm --filter @workspace/api-server run build
