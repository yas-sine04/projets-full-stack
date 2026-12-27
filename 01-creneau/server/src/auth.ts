import { createHash, randomBytes, scrypt as scryptCb, timingSafeEqual, type ScryptOptions } from "node:crypto";
import { type Db, type Queryable, violatedConstraint } from "./db.js";
import { AppError } from "./errors.js";

export interface User {
  id: number;
  email: string;
  name: string;
  role: "member" | "admin";
}

export const SESSION_COOKIE = "creneau_session";
export const SESSION_DAYS = 7;
const PARAMS = { N: 2 ** 15, r: 8, p: 3 };

function scrypt(password: string, salt: Buffer, options: ScryptOptions): Promise<Buffer> {
  return new Promise((resolve, reject) =>
    scryptCb(password.normalize("NFKC"), salt, 32, { ...options, maxmem: 128 * 1024 * 1024 }, (error, key) =>
      error ? reject(error) : resolve(key),
    ),
  );
}

export async function hashPassword(password: string): Promise<string> {
  const salt = randomBytes(16);
  const key = await scrypt(password, salt, PARAMS);
  return ["scrypt", PARAMS.N, PARAMS.r, PARAMS.p, salt.toString("base64"), key.toString("base64")].join("$");
}

export async function verifyPassword(password: string, stored: string): Promise<boolean> {
  const [scheme, N, r, p, salt, key] = stored.split("$");
  if (scheme !== "scrypt" || !salt || !key) return false;
  const expected = Buffer.from(key, "base64");
  const actual = await scrypt(password, Buffer.from(salt, "base64"), { N: Number(N), r: Number(r), p: Number(p) });
  return timingSafeEqual(actual, expected);
}

// Vérifié quand le compte n'existe pas, pour que la durée de réponse ne le révèle pas.
const decoyHash = hashPassword(randomBytes(16).toString("hex"));

const digest = (token: string) => createHash("sha256").update(token).digest();

export async function createUser(
  db: Queryable,
  input: { email: string; name: string; password: string; role?: User["role"] },
): Promise<User> {
  try {
    const { rows } = await db.query<User>(
      "INSERT INTO users (email, name, password_hash, role) VALUES ($1, $2, $3, $4) RETURNING id, email, name, role",
      [input.email, input.name, await hashPassword(input.password), input.role ?? "member"],
    );
    return rows[0]!;
  } catch (error) {
    if (violatedConstraint(error) === "users_email_unique") {
      throw new AppError(409, "EMAIL_TAKEN", "Un compte existe déjà avec cette adresse.");
    }
    throw error;
  }
}

export async function checkCredentials(db: Db, email: string, password: string): Promise<User> {
  const { rows } = await db.query<User & { password_hash: string }>(
    "SELECT id, email, name, role, password_hash FROM users WHERE lower(email) = lower($1)",
    [email],
  );
  const found = rows[0];
  const valid = await verifyPassword(password, found?.password_hash ?? (await decoyHash));
  if (!found || !valid) throw new AppError(401, "BAD_CREDENTIALS", "Adresse ou mot de passe incorrect.");
  return { id: found.id, email: found.email, name: found.name, role: found.role };
}

export async function openSession(db: Db, userId: number): Promise<string> {
  const token = randomBytes(32).toString("base64url");
  await db.query("DELETE FROM sessions WHERE expires_at < now()");
  await db.query("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES ($1, $2, now() + make_interval(days => $3))", [
    digest(token),
    userId,
    SESSION_DAYS,
  ]);
  return token;
}

export async function closeSession(db: Db, token: string): Promise<void> {
  await db.query("DELETE FROM sessions WHERE token_hash = $1", [digest(token)]);
}

export async function userFromToken(db: Db, token: string): Promise<User | null> {
  const { rows } = await db.query<User>(
    `SELECT u.id, u.email, u.name, u.role FROM sessions s JOIN users u ON u.id = s.user_id
     WHERE s.token_hash = $1 AND s.expires_at > now()`,
    [digest(token)],
  );
  return rows[0] ?? null;
}

/** Crée le premier administrateur s'il n'en existe aucun. */
export async function ensureAdmin(db: Db, admin: { email: string; password: string }): Promise<void> {
  const { rowCount } = await db.query("SELECT 1 FROM users WHERE role = 'admin' LIMIT 1");
  if (!rowCount) await createUser(db, { ...admin, name: "Administration", role: "admin" });
}
