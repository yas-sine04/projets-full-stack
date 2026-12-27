import { readdir, readFile } from "node:fs/promises";
import pg from "pg";

// Les identifiants bigint tiennent largement dans un number JavaScript.
pg.types.setTypeParser(pg.types.builtins.INT8, Number);

export type Db = pg.Pool;
export type Tx = pg.PoolClient;
export type Queryable = Pick<pg.Pool, "query">;

export function createPool(databaseUrl: string): Db {
  return new pg.Pool({ connectionString: databaseUrl, max: 10, connectionTimeoutMillis: 5_000 });
}

export async function transaction<T>(db: Db, run: (tx: Tx) => Promise<T>): Promise<T> {
  const tx = await db.connect();
  let broken: Error | undefined;
  try {
    await tx.query("BEGIN");
    const result = await run(tx);
    await tx.query("COMMIT");
    return result;
  } catch (error) {
    // Si le ROLLBACK échoue, la connexion est inutilisable : on la retire du pool.
    await tx.query("ROLLBACK").catch((e: Error) => (broken = e));
    throw error;
  } finally {
    tx.release(broken);
  }
}

const MIGRATIONS = new URL("../migrations/", import.meta.url);

/** Applique les migrations manquantes ; le verrou évite que deux instances migrent en même temps. */
export async function migrate(db: Db): Promise<void> {
  const files = (await readdir(MIGRATIONS)).filter((f) => f.endsWith(".sql")).sort();
  await transaction(db, async (tx) => {
    await tx.query("SELECT pg_advisory_xact_lock(727001)");
    await tx.query("CREATE TABLE IF NOT EXISTS migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())");
    const done = new Set((await tx.query<{ name: string }>("SELECT name FROM migrations")).rows.map((r) => r.name));
    for (const file of files) {
      if (done.has(file)) continue;
      await tx.query(await readFile(new URL(file, MIGRATIONS), "utf8"));
      await tx.query("INSERT INTO migrations (name) VALUES ($1)", [file]);
    }
  });
}

/** Nom de la contrainte violée, si l'erreur vient de PostgreSQL. */
export function violatedConstraint(error: unknown): string | undefined {
  return error instanceof pg.DatabaseError ? error.constraint : undefined;
}
