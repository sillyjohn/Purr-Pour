/** Runs real PostgreSQL domain integration checks without exposing service ports. */
import {spawnSync} from "node:child_process";
import {readFile} from "node:fs/promises";
import {fileURLToPath} from "node:url";

if (process.env.REPLIT_DEPLOYMENT === "1" || process.env.NODE_ENV === "production") throw new Error("Development checks only");
const root = fileURLToPath(new URL("../../", import.meta.url));
const project = `${root}services/coffee-api`;
const build = spawnSync("mvn", ["-q", "-f", `${project}/pom.xml`, "test-compile", "dependency:build-classpath", "-Dmdep.outputFile=target/check-classpath.txt"], {stdio: "inherit"});
if (build.status !== 0) process.exit(build.status ?? 1);
const database = new URL(process.env.DATABASE_URL!);
const cp = `${project}/target/classes:${project}/target/test-classes:${(await readFile(`${project}/target/check-classpath.txt`, "utf8")).trim()}`;
const run = spawnSync("java", ["-cp", cp, "com.purrandpour.CoffeeStoreChecks"], {
  stdio: "inherit",
  env: {...process.env, SHOP_TIMEZONE: "America/Los_Angeles",
    COFFEE_JDBC_URL: `jdbc:postgresql://${database.hostname}:${database.port || "5432"}${database.pathname}${database.search}`,
    COFFEE_DB_USER: decodeURIComponent(database.username), COFFEE_DB_PASSWORD: decodeURIComponent(database.password)},
});
process.exit(run.status ?? 1);
