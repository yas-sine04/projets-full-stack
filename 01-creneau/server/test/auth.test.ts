import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { hashPassword, verifyPassword } from "../src/auth.js";
import { loadConfig } from "../src/config.js";
import { migrate } from "../src/db.js";
import { ORIGIN, PASSWORD, startApp } from "./helpers.js";

let t: Awaited<ReturnType<typeof startApp>>;
beforeAll(async () => void (t = await startApp()));
afterAll(() => t.stop());

const post = (url: string, payload: object, headers = {}) => t.app.inject({ method: "POST", url, payload, headers });

describe("mots de passe", () => {
  it("vérifie le bon mot de passe et sale chaque empreinte", async () => {
    const [a, b] = await Promise.all([hashPassword("secret"), hashPassword("secret")]);
    expect(a).not.toBe(b);
    expect(await verifyPassword("secret", a)).toBe(true);
    expect(await verifyPassword("Secret", a)).toBe(false);
    expect(await verifyPassword("secret", "corrompu")).toBe(false);
  });
});

describe("comptes et sessions", () => {
  it("inscrit, connecte et déconnecte", async () => {
    const created = await post("/api/auth/register", { email: "Lea@demo.test", name: " Léa ", password: PASSWORD });
    expect(created.statusCode).toBe(201);
    expect(created.json().user).toEqual({ id: expect.any(Number), email: "Lea@demo.test", name: "Léa", role: "member" });
    const cookie = created.cookies[0]!;
    expect(cookie).toMatchObject({ httpOnly: true, sameSite: "Lax" });

    const cookies = { [cookie.name]: cookie.value };
    expect((await t.app.inject({ url: "/api/auth/me", cookies })).statusCode).toBe(200);
    expect((await t.app.inject({ method: "POST", url: "/api/auth/logout", cookies })).statusCode).toBe(204);
    // Le jeton est révoqué côté serveur, pas seulement effacé du navigateur.
    expect((await t.app.inject({ url: "/api/auth/me", cookies })).statusCode).toBe(401);
  });

  it("ne permet pas de s'attribuer le rôle administrateur", async () => {
    const res = await post("/api/auth/register", { email: "pirate@demo.test", name: "P", password: PASSWORD, role: "admin" });
    expect(res.json().user.role).toBe("member");
  });

  it("refuse une adresse déjà prise, sans tenir compte de la casse", async () => {
    const user = await t.user();
    const res = await post("/api/auth/register", { email: user.email.toUpperCase(), name: "X", password: PASSWORD });
    expect([res.statusCode, res.json().code]).toEqual([409, "EMAIL_TAKEN"]);
  });

  it("répond de la même façon à un compte inconnu et à un mauvais mot de passe", async () => {
    const user = await t.user();
    const wrong = await post("/api/auth/login", { email: user.email, password: "faux" });
    const unknown = await post("/api/auth/login", { email: "personne@demo.test", password: "faux" });
    expect(wrong.statusCode).toBe(401);
    expect(unknown.body).toBe(wrong.body);
  });

  it("refuse une session expirée", async () => {
    const user = await t.user();
    const request = await t.as(user);
    await t.db.query("UPDATE sessions SET expires_at = now() - interval '1 second' WHERE user_id = $1", [user.id]);
    expect((await request("GET", "/auth/me")).statusCode).toBe(401);
  });

  it("refuse un mot de passe trop court avec un message exploitable", async () => {
    const res = await post("/api/auth/register", { email: "a@demo.test", name: "A", password: "court" });
    expect(res.statusCode).toBe(400);
    expect(res.json().details).toEqual([{ field: "password", message: expect.stringContaining("10 caractères") }]);
  });

  it("refuse les écritures venant d'un autre site", async () => {
    const body = { email: "x@demo.test", password: "x" };
    expect((await post("/api/auth/login", body, { origin: "http://evil.test" })).json().code).toBe("BAD_ORIGIN");
    expect((await post("/api/auth/login", body, { origin: ORIGIN })).json().code).toBe("BAD_CREDENTIALS");
  });

  it("limite les tentatives de connexion", async () => {
    const strict = await startApp({ authRateLimit: 3 });
    try {
      const codes = [];
      for (let i = 0; i < 4; i++) {
        const res = await strict.app.inject({ method: "POST", url: "/api/auth/login", payload: { email: "a@demo.test", password: "x" } });
        codes.push(res.statusCode);
      }
      expect(codes).toEqual([401, 401, 401, 429]);
    } finally {
      await strict.stop();
    }
  });
});

describe("exploitation", () => {
  it("rejoue les migrations sans effet", async () => {
    await expect(migrate(t.db)).resolves.toBeUndefined();
  });
  it("refuse une configuration incomplète", () => {
    expect(() => loadConfig({})).toThrow(/DATABASE_URL/);
    expect(() => loadConfig({ DATABASE_URL: "x", ADMIN_EMAIL: "a@demo.test" })).toThrow(/ensemble/);
  });
  it("répond en JSON aux routes et corps invalides", async () => {
    expect((await t.app.inject({ url: "/api/inconnu" })).json().code).toBe("NOT_FOUND");
    const res = await t.app.inject({ method: "POST", url: "/api/auth/login", payload: "{", headers: { "content-type": "application/json" } });
    expect([res.statusCode, res.json().code]).toEqual([400, "BAD_REQUEST"]);
  });
});
