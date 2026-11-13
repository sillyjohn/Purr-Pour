---
name: OpenAPI request schemas
description: Avoid generated export collisions when adding request bodies.
---

Use named component schemas for new request bodies rather than inline body objects.

**Why:** This workspace exports both generated Zod validators and generated types from one barrel. Inline bodies can cause both generators to export the same operation-based name, failing TypeScript with duplicate exports.

**How to apply:** Reference a named input schema from the operation, regenerate, and keep the generated exports untouched.
