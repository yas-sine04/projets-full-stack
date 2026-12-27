import { z } from "zod";

const schema = z.object({
  DATABASE_URL: z.string().min(1),
  HOST: z.string().default("0.0.0.0"),
  PORT: z.coerce.number().int().default(3001),
  /** Origine publique de l'application, utilisée pour refuser les requêtes d'autres sites. */
  APP_ORIGIN: z.url().default("http://localhost:3001"),
  TIME_ZONE: z.string().default("Europe/Paris"),
  TRUST_PROXY: z.stringbool().default(false),
  ADMIN_EMAIL: z.email().optional(),
  ADMIN_PASSWORD: z.string().min(10).optional(),
  WEB_DIR: z.string().optional(),
  LOG_LEVEL: z.string().default("info"),
});

export interface Config {
  databaseUrl: string;
  host: string;
  port: number;
  appOrigin: string;
  timeZone: string;
  trustProxy: boolean;
  admin?: { email: string; password: string };
  webDir?: string;
  logLevel: string;
  /** Tentatives de connexion ou d'inscription autorisées par minute et par IP. */
  authRateLimit: number;
  maxUpcomingBookings: number;
  horizonDays: number;
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const parsed = schema.safeParse(env);
  if (!parsed.success) {
    throw new Error(`Configuration invalide :\n${z.prettifyError(parsed.error)}`);
  }
  const e = parsed.data;
  if (Boolean(e.ADMIN_EMAIL) !== Boolean(e.ADMIN_PASSWORD)) {
    throw new Error("ADMIN_EMAIL et ADMIN_PASSWORD doivent être définis ensemble.");
  }
  return {
    databaseUrl: e.DATABASE_URL,
    host: e.HOST,
    port: e.PORT,
    appOrigin: new URL(e.APP_ORIGIN).origin,
    timeZone: e.TIME_ZONE,
    trustProxy: e.TRUST_PROXY,
    admin: e.ADMIN_EMAIL && e.ADMIN_PASSWORD ? { email: e.ADMIN_EMAIL, password: e.ADMIN_PASSWORD } : undefined,
    webDir: e.WEB_DIR,
    logLevel: e.LOG_LEVEL,
    authRateLimit: 10,
    maxUpcomingBookings: 20,
    horizonDays: 180,
  };
}
