import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { day, startApp } from "./helpers.js";

let t: Awaited<ReturnType<typeof startApp>>;
beforeAll(async () => void (t = await startApp()));
afterAll(() => t.stop());

const slot = (roomId: number, extra: object = {}) => ({ roomId, title: "Réunion", date: day(7), start: 600, end: 660, ...extra });

describe("réserver", () => {
  it("crée une réservation visible dans le planning du jour et dans les siennes", async () => {
    const [user, room] = await Promise.all([t.user(), t.room()]);
    const request = await t.as(user);
    const res = await request("POST", "/bookings", slot(room.id));
    expect(res.statusCode).toBe(201);
    const [booking] = res.json().bookings;
    expect(booking).toMatchObject({ roomId: room.id, userId: user.id, date: day(7), start: 600, end: 660, seriesId: null });

    const ids = async (path: string) => (await request("GET", path)).json().bookings.map((b: { id: number }) => b.id);
    expect(await ids(`/bookings?date=${day(7)}`)).toContain(booking.id);
    expect(await ids(`/bookings?date=${day(8)}`)).not.toContain(booking.id);
    expect(await ids("/bookings/mine")).toEqual([booking.id]);
  });

  it("refuse tout chevauchement mais accepte les créneaux qui se touchent", async () => {
    const room = await t.room();
    const request = await t.as(await t.user());
    await request("POST", "/bookings", slot(room.id));
    for (const [start, end] of [[600, 660], [585, 615], [645, 675], [615, 645], [540, 720]]) {
      const res = await request("POST", "/bookings", slot(room.id, { start, end }));
      expect([res.statusCode, res.json().code], `${start}-${end}`).toEqual([409, "SLOT_TAKEN"]);
    }
    expect((await request("POST", "/bookings", slot(room.id, { start: 540, end: 600 }))).statusCode).toBe(201);
    expect((await request("POST", "/bookings", slot(room.id, { start: 660, end: 720 }))).statusCode).toBe(201);
  });

  it("n'accorde le créneau qu'à une seule de 30 demandes simultanées", async () => {
    const room = await t.room();
    const clients = await Promise.all(Array.from({ length: 6 }, async () => t.as(await t.user())));
    const results = await Promise.all(
      Array.from({ length: 30 }, (_, i) =>
        clients[i % 6]!("POST", "/bookings", slot(room.id, { start: 600 + 15 * (i % 3), end: 660 + 15 * (i % 3) })),
      ),
    );
    const codes = results.map((r) => r.statusCode);
    expect(codes.filter((c) => c === 201)).toHaveLength(1);
    expect(codes.filter((c) => c === 409)).toHaveLength(29);
  });

  it("empêche le chevauchement en base même sans passer par l'application", async () => {
    const [user, room] = await Promise.all([t.user(), t.room()]);
    const insert = () =>
      t.db.query("INSERT INTO bookings (room_id, user_id, title, during) VALUES ($1, $2, 'x', '[2030-01-01 10:00Z, 2030-01-01 11:00Z)')", [room.id, user.id]);
    await insert();
    await expect(insert()).rejects.toThrow(/bookings_no_overlap/);
  });

  it.each([
    ["dans le passé", { date: day(-1) }, 422, "IN_PAST"],
    ["trop loin", { date: day(500) }, 422, "TOO_FAR"],
    ["trop longue", { start: 480, end: 735 }, 422, "BAD_DURATION"],
    ["à l'envers", { start: 660, end: 600 }, 422, "BAD_DURATION"],
    ["avant l'ouverture", { start: 465, end: 525 }, 422, "OUTSIDE_HOURS"],
    ["après la fermeture", { start: 1155, end: 1215 }, 422, "OUTSIDE_HOURS"],
    ["hors quart d'heure", { start: 601 }, 400, "INVALID_INPUT"],
    ["sans objet", { title: "  " }, 400, "INVALID_INPUT"],
    ["à une date inexistante", { date: "2027-02-30" }, 400, "INVALID_INPUT"],
    ["dans une salle inconnue", { roomId: 999_999 }, 404, "NOT_FOUND"],
  ])("refuse une réservation %s", async (_, change, status, code) => {
    const room = await t.room();
    const request = await t.as(await t.user());
    const res = await request("POST", "/bookings", slot(room.id, change));
    expect([res.statusCode, res.json().code]).toEqual([status, code]);
  });

  it("applique le quota exactement, même sous des demandes simultanées", async () => {
    const small = await startApp({ maxUpcomingBookings: 3 });
    try {
      const request = await small.as(await small.user());
      const rooms = await Promise.all(Array.from({ length: 8 }, () => small.room()));
      const results = await Promise.all(rooms.map((r) => request("POST", "/bookings", slot(r.id))));
      expect(results.filter((r) => r.statusCode === 201)).toHaveLength(3);
      expect(results.find((r) => r.statusCode === 409)!.json().code).toBe("QUOTA");
    } finally {
      await small.stop();
    }
  });
});

describe("séries hebdomadaires", () => {
  it("garde la même heure locale après un changement d'heure", async () => {
    // Dernier dimanche de mars, au plus tôt dans deux semaines ; la série commence le mercredi précédent.
    const min = Date.now() + 14 * 86_400_000;
    let year = new Date().getUTCFullYear();
    let change: Date;
    do {
      change = new Date(Date.UTC(year++, 2, 31));
      change.setUTCDate(31 - change.getUTCDay());
    } while (change.getTime() < min);
    const date = new Date(change.getTime() - 4 * 86_400_000).toISOString().slice(0, 10);

    const room = await t.room();
    const request = await t.as(await t.user());
    const { bookings } = (await request("POST", "/bookings", slot(room.id, { date, weeks: 2 }))).json();
    expect(bookings.map((b: { start: number }) => b.start)).toEqual([600, 600]);
    expect(bookings.map((b: { startsAt: string }) => b.startsAt.slice(11, 16))).toEqual(["09:00", "08:00"]);
  });

  it("est créée entièrement ou pas du tout, en indiquant les dates en conflit", async () => {
    const room = await t.room();
    const [first, second] = await Promise.all([t.as(await t.user()), t.as(await t.user())]);
    await first("POST", "/bookings", slot(room.id, { date: day(21) }));
    const res = await second("POST", "/bookings", slot(room.id, { weeks: 4 }));
    expect(res.statusCode).toBe(409);
    expect(res.json().details).toEqual([{ date: day(21), start: 600, end: 660 }]);
    expect((await second("GET", "/bookings/mine")).json().bookings).toEqual([]);
  });

  it("s'annule en entier ou une occurrence à la fois", async () => {
    const room = await t.room();
    const request = await t.as(await t.user());
    const { bookings } = (await request("POST", "/bookings", slot(room.id, { weeks: 4 }))).json();
    expect((await request("DELETE", `/bookings/${bookings[1].id}`)).json()).toEqual({ cancelled: 1 });
    expect((await request("DELETE", `/bookings/${bookings[0].id}?scope=series`)).json()).toEqual({ cancelled: 3 });
  });
});

describe("annuler", () => {
  it("libère le créneau", async () => {
    const room = await t.room();
    const request = await t.as(await t.user());
    const { bookings } = (await request("POST", "/bookings", slot(room.id))).json();
    expect((await request("DELETE", `/bookings/${bookings[0].id}`)).statusCode).toBe(200);
    expect((await request("DELETE", `/bookings/${bookings[0].id}`)).statusCode).toBe(404);
    expect((await request("POST", "/bookings", slot(room.id))).statusCode).toBe(201);
  });

  it("est réservé à l'auteur et aux administrateurs", async () => {
    const room = await t.room();
    const [owner, other, admin] = await Promise.all([t.as(await t.user()), t.as(await t.user()), t.as(await t.user("admin"))]);
    const { bookings } = (await owner("POST", "/bookings", slot(room.id))).json();
    expect((await other("DELETE", `/bookings/${bookings[0].id}`)).statusCode).toBe(403);
    expect((await admin("DELETE", `/bookings/${bookings[0].id}`)).statusCode).toBe(200);
  });

  it("est impossible une fois la réservation commencée", async () => {
    const [user, room] = await Promise.all([t.user(), t.room()]);
    const { rows } = await t.db.query(
      "INSERT INTO bookings (room_id, user_id, title, during) VALUES ($1, $2, 'x', tstzrange(now() - interval '1 hour', now() + interval '1 hour')) RETURNING id",
      [room.id, user.id],
    );
    const res = await (await t.as(user))("DELETE", `/bookings/${rows[0].id}`);
    expect([res.statusCode, res.json().code]).toEqual([409, "ALREADY_STARTED"]);
  });
});

describe("salles", () => {
  const body = { name: "Nouvelle", capacity: 5, equipment: ["Écran"], opensAt: 540, closesAt: 1080, active: true };

  it("sont gérées par les administrateurs uniquement", async () => {
    const [member, admin] = await Promise.all([t.as(await t.user()), t.as(await t.user("admin"))]);
    expect((await member("POST", "/rooms", body)).statusCode).toBe(403);
    const created = await admin("POST", "/rooms", body);
    expect(created.statusCode).toBe(201);
    const { id } = created.json().room;
    expect((await member("PUT", `/rooms/${id}`, body)).statusCode).toBe(403);
    expect((await admin("PUT", `/rooms/${id}`, { ...body, capacity: 9 })).json().room.capacity).toBe(9);
    expect((await admin("POST", "/rooms", { ...body, name: "NOUVELLE" })).json().code).toBe("ROOM_NAME_TAKEN");
    expect((await admin("PUT", "/rooms/999999", { ...body, name: "Z" })).statusCode).toBe(404);
    expect((await admin("POST", "/rooms", { ...body, name: "Y", closesAt: 540 })).statusCode).toBe(400);
  });

  it("ne se désactivent que sans réservation à venir, puis disparaissent pour les membres", async () => {
    const room = await t.room();
    const [member, admin] = await Promise.all([t.as(await t.user()), t.as(await t.user("admin"))]);
    const { bookings } = (await member("POST", "/bookings", slot(room.id))).json();
    const off = () => admin("PUT", `/rooms/${room.id}`, { ...body, name: room.name, active: false });
    expect((await off()).json().code).toBe("ROOM_HAS_BOOKINGS");
    await member("DELETE", `/bookings/${bookings[0].id}`);
    expect((await off()).statusCode).toBe(200);

    const ids = (await member("GET", "/rooms")).json().rooms.map((r: { id: number }) => r.id);
    expect(ids).not.toContain(room.id);
    expect((await member("POST", "/bookings", slot(room.id))).statusCode).toBe(404);
  });

  it("exigent une connexion", async () => {
    for (const url of ["/api/rooms", `/api/bookings?date=${day(1)}`, "/api/bookings/mine"]) {
      expect((await t.app.inject({ url })).statusCode, url).toBe(401);
    }
  });
});
