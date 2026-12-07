/** Explicit operator script for initializing an external PostgreSQL database (e.g. Railway or Neon). Never run during Replit publish or app startup. */
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import pg from "pg";

if (process.env.REPLIT_DEPLOYMENT === "1") {
  throw new Error("This script is for explicit external database setup only and must not run during Replit deployment.");
}

const targetUrl = process.env.TARGET_DATABASE_URL?.trim();
if (!targetUrl) {
  throw new Error("TARGET_DATABASE_URL is required (point it at your external Railway/Neon PostgreSQL database).");
}

if (process.env.DATABASE_URL && targetUrl === process.env.DATABASE_URL.trim() && process.env.ALLOW_CURRENT_DATABASE_URL !== "true") {
  throw new Error("Refusing to run against the workspace DATABASE_URL. Pass TARGET_DATABASE_URL for your external database.");
}

const sqlFiles = [
  "../../backend/coffee-api/src/main/resources/schema.sql",
  "../../backend/coffee-api/src/main/resources/migrations/002_admin_operations.sql",
  "../../backend/coffee-api/src/main/resources/migrations/003_preparation_timestamps.sql",
  "../../backend/coffee-api/src/main/resources/migrations/004_shop_subtitle.sql",
  "../../backend/coffee-api/src/main/resources/migrations/005_diagram_runs.sql",
];

const db = new pg.Client({ connectionString: targetUrl });
try {
  await db.connect();
  for (const relPath of sqlFiles) {
    const absPath = fileURLToPath(new URL(relPath, import.meta.url));
    await db.query(await readFile(absPath, "utf8"));
    process.stdout.write(`Applied ${relPath.split("/").pop()}\n`);
  }
  process.stdout.write("External Purra & Pour database initialized.\n");
} finally {
  await db.end();
}
