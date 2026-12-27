import { ensureAdmin } from "./auth.js";
import { buildApp } from "./app.js";
import { loadConfig } from "./config.js";
import { createPool, migrate } from "./db.js";

const config = loadConfig();
const db = createPool(config.databaseUrl);
await migrate(db);
if (config.admin) await ensureAdmin(db, config.admin);

const app = await buildApp(config, db);
db.on("error", (error) => app.log.error(error, "Connexion PostgreSQL perdue"));
await app.listen({ host: config.host, port: config.port });

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.once(signal, async () => {
    await app.close();
    await db.end();
  });
}
