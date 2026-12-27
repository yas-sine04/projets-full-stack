import cookie from "@fastify/cookie";
import helmet from "@fastify/helmet";
import rateLimit from "@fastify/rate-limit";
import fastifyStatic from "@fastify/static";
import Fastify, { type FastifyReply, type FastifyRequest } from "fastify";
import { z } from "zod";
import * as auth from "./auth.js";
import * as bookings from "./bookings.js";
import type { Config } from "./config.js";
import type { Db } from "./db.js";
import { AppError } from "./errors.js";
import * as rooms from "./rooms.js";

const quarter = z.number().int().min(0).max(1440).multipleOf(15);
const isoDate = z.iso.date();
const idParam = z.object({ id: z.coerce.number().int().positive().max(Number.MAX_SAFE_INTEGER) });
const credentials = z.object({ email: z.email().max(254), password: z.string().min(1).max(200) });
const registration = z.object({
  email: z.email("Adresse e-mail invalide.").max(254),
  name: z.string().trim().min(1, "Le nom est requis.").max(80),
  password: z.string().min(10, "Le mot de passe doit contenir au moins 10 caractères.").max(200),
});
const roomBody = z
  .object({
    name: z.string().trim().min(1, "Le nom est requis.").max(60),
    capacity: z.number().int().min(1).max(500),
    equipment: z.array(z.string().trim().min(1).max(40)).max(12),
    opensAt: quarter.min(240, "Une salle ouvre au plus tôt à 04:00."),
    closesAt: quarter.max(1425, "Une salle ferme au plus tard à 23:45."),
    active: z.boolean(),
  })
  .refine((r) => r.opensAt < r.closesAt, { path: ["closesAt"], message: "La fermeture doit suivre l'ouverture." });
const bookingBody = z.object({
  roomId: z.number().int().positive(),
  title: z.string().trim().min(1, "L'objet est requis.").max(120),
  date: isoDate,
  start: quarter,
  end: quarter,
  weeks: z.number().int().min(1).max(12).default(1),
});

export async function buildApp(config: Config, db: Db) {
  const app = Fastify({
    trustProxy: config.trustProxy,
    bodyLimit: 32 * 1024,
    logger: config.logLevel === "silent" ? false : { level: config.logLevel, redact: ["req.headers.cookie"] },
  });

  const https = config.appOrigin.startsWith("https:");
  await app.register(helmet, {
    // Forcer HTTPS sur une installation en HTTP simple empêcherait le chargement de l'interface.
    contentSecurityPolicy: { directives: { upgradeInsecureRequests: https ? [] : null } },
    strictTransportSecurity: https,
  });
  await app.register(cookie);
  await app.register(rateLimit, { global: false });

  app.setErrorHandler((error: Error & { statusCode?: number }, request, reply) => {
    if (error instanceof AppError) {
      return reply.status(error.status).send({ code: error.code, message: error.message, details: error.details });
    }
    if (error instanceof z.ZodError) {
      const fields = error.issues.map((i) => ({ field: i.path.join("."), message: i.message }));
      return reply.status(400).send({ code: "INVALID_INPUT", message: fields[0]?.message ?? "Requête invalide.", details: fields });
    }
    if (error.statusCode === 429) {
      return reply.status(429).send({ code: "RATE_LIMITED", message: "Trop de tentatives. Réessayez dans une minute." });
    }
    if (error.statusCode && error.statusCode < 500) {
      return reply.status(error.statusCode).send({ code: "BAD_REQUEST", message: "Requête invalide." });
    }
    request.log.error(error);
    return reply.status(500).send({ code: "INTERNAL", message: "Une erreur inattendue est survenue." });
  });

  // Protection CSRF, en complément du cookie SameSite : un navigateur joint toujours Origin à ces requêtes.
  app.addHook("onRequest", async (request) => {
    const { origin } = request.headers;
    if (!["GET", "HEAD", "OPTIONS"].includes(request.method) && origin && origin !== config.appOrigin) {
      throw new AppError(403, "BAD_ORIGIN", "Origine de la requête refusée.");
    }
  });

  async function requireUser(request: FastifyRequest): Promise<auth.User> {
    const token = request.cookies[auth.SESSION_COOKIE];
    const user = token ? await auth.userFromToken(db, token) : null;
    if (!user) throw new AppError(401, "UNAUTHENTICATED", "Connectez-vous pour continuer.");
    return user;
  }
  async function requireAdmin(request: FastifyRequest): Promise<auth.User> {
    const user = await requireUser(request);
    if (user.role !== "admin") throw new AppError(403, "FORBIDDEN", "Action réservée aux administrateurs.");
    return user;
  }
  const cookieOptions = {
    path: "/",
    httpOnly: true,
    sameSite: "lax" as const,
    secure: https,
  };
  async function signIn(reply: FastifyReply, user: auth.User) {
    const token = await auth.openSession(db, user.id);
    reply.setCookie(auth.SESSION_COOKIE, token, { ...cookieOptions, maxAge: auth.SESSION_DAYS * 86_400 });
    return { user };
  }

  const limited = { config: { rateLimit: { max: config.authRateLimit, timeWindow: "1 minute" } } };

  app.get("/api/health", async () => {
    await db.query("SELECT 1");
    return { status: "ok" };
  });

  app.get("/api/settings", async () => ({ timeZone: config.timeZone, horizonDays: config.horizonDays }));

  app.post("/api/auth/register", limited, async (request, reply) => {
    const user = await auth.createUser(db, registration.parse(request.body));
    reply.status(201);
    return signIn(reply, user);
  });
  app.post("/api/auth/login", limited, async (request, reply) => {
    const { email, password } = credentials.parse(request.body);
    return signIn(reply, await auth.checkCredentials(db, email, password));
  });
  app.post("/api/auth/logout", async (request, reply) => {
    const token = request.cookies[auth.SESSION_COOKIE];
    if (token) await auth.closeSession(db, token);
    return reply.clearCookie(auth.SESSION_COOKIE, cookieOptions).status(204).send();
  });
  app.get("/api/auth/me", async (request) => ({ user: await requireUser(request) }));

  app.get("/api/rooms", async (request) => {
    const user = await requireUser(request);
    return { rooms: await rooms.listRooms(db, user.role === "admin") };
  });
  app.post("/api/rooms", async (request, reply) => {
    await requireAdmin(request);
    reply.status(201);
    return { room: await rooms.createRoom(db, roomBody.parse(request.body)) };
  });
  app.put("/api/rooms/:id", async (request) => {
    await requireAdmin(request);
    const { id } = idParam.parse(request.params);
    return { room: await rooms.updateRoom(db, id, roomBody.parse(request.body)) };
  });

  app.get("/api/bookings", async (request) => {
    await requireUser(request);
    const { date } = z.object({ date: isoDate }).parse(request.query);
    return { bookings: await bookings.bookingsOn(db, config.timeZone, date) };
  });
  app.get("/api/bookings/mine", async (request) => {
    const user = await requireUser(request);
    return { bookings: await bookings.upcomingBookings(db, config.timeZone, user.id) };
  });
  app.post("/api/bookings", async (request, reply) => {
    const user = await requireUser(request);
    const created = await bookings.createBookings(db, config, user, bookingBody.parse(request.body));
    reply.status(201);
    return { bookings: created };
  });
  app.delete("/api/bookings/:id", async (request) => {
    const user = await requireUser(request);
    const { id } = idParam.parse(request.params);
    const { scope } = z.object({ scope: z.enum(["one", "series"]).default("one") }).parse(request.query);
    return { cancelled: await bookings.cancelBooking(db, user, id, scope === "series") };
  });

  if (config.webDir) await app.register(fastifyStatic, { root: config.webDir });
  app.setNotFoundHandler((request, reply) => {
    if (config.webDir && request.method === "GET" && !request.url.startsWith("/api/")) return reply.sendFile("index.html");
    return reply.status(404).send({ code: "NOT_FOUND", message: "Ressource introuvable." });
  });

  return app;
}
