/** Données de démonstration. Refuse de s'exécuter sur une base qui contient déjà des salles. */
import { createUser } from "./auth.js";
import { createBookings } from "./bookings.js";
import { loadConfig } from "./config.js";
import { createPool, migrate } from "./db.js";
import { createRoom } from "./rooms.js";

const config = loadConfig();
const db = createPool(config.databaseUrl);
await migrate(db);
if ((await db.query("SELECT 1 FROM rooms LIMIT 1")).rowCount) {
  console.error("La base contient déjà des salles : aucune donnée ajoutée.");
  process.exit(1);
}

const password = "demo-creneau-2026";
await createUser(db, { email: "admin@demo.test", name: "Camille Admin", password, role: "admin" });
const alice = await createUser(db, { email: "alice@demo.test", name: "Alice Martin", password });
const bilal = await createUser(db, { email: "bilal@demo.test", name: "Bilal Haddad", password });

const base = { opensAt: 480, closesAt: 1200, active: true };
const lumiere = await createRoom(db, { ...base, name: "Lumière", capacity: 12, equipment: ["Écran", "Visio"] });
const curie = await createRoom(db, { ...base, name: "Curie", capacity: 6, equipment: ["Tableau blanc"] });
await createRoom(db, { ...base, name: "Hugo", capacity: 4, equipment: ["Écran"] });
await createRoom(db, { ...base, name: "Agora", capacity: 40, equipment: ["Sono", "Visio", "Estrade"], opensAt: 540, closesAt: 1320 });

const tomorrow = new Date(Date.now() + 86_400_000).toLocaleDateString("sv-SE", { timeZone: config.timeZone });
await createBookings(db, config, alice, { roomId: lumiere.id, title: "Point d'équipe", date: tomorrow, start: 570, end: 630, weeks: 4 });
await createBookings(db, config, bilal, { roomId: lumiere.id, title: "Entretien", date: tomorrow, start: 840, end: 900, weeks: 1 });
await createBookings(db, config, bilal, { roomId: curie.id, title: "Atelier maquettes", date: tomorrow, start: 600, end: 720, weeks: 1 });
await db.end();
console.log(`Comptes : admin@demo.test, alice@demo.test, bilal@demo.test — mot de passe : ${password}`);
