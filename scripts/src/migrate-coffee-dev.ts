/** Explicit post-merge development migrations; not an app startup or deploy hook. */
import {readFile} from "node:fs/promises";
import {fileURLToPath} from "node:url";
import pg from "pg";

if (process.env.REPLIT_DEPLOYMENT === "1" || process.env.NODE_ENV === "production") {
  throw new Error("This command is development-only. It must never run during publish/startup.");
}
const db = new pg.Client({connectionString: process.env.DATABASE_URL});
try {
  await db.connect();
  for (const name of ["002_admin_operations.sql", "003_preparation_timestamps.sql", "004_shop_subtitle.sql", "005_diagram_runs.sql"]) {
    const path = fileURLToPath(new URL(`../../backend/coffee-api/src/main/resources/migrations/${name}`, import.meta.url));
    await db.query(await readFile(path, "utf8"));
  }
  process.stdout.write("Coffee development migrations applied.\n");
} finally {await db.end();}
