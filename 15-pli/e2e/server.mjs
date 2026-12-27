// Lance le serveur compilé sur une base neuve, avec un DNS de papier : rien ne sort de la machine.
import { execFileSync, spawn } from "node:child_process";
import { createSocket } from "node:dgram";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres"), port = Number(process.env.PORT);

const TXT = 16, MX = 15, A = 1;
const text = (s) => Buffer.concat([Buffer.from([s.length]), Buffer.from(s)]);
const name = (s) => Buffer.concat([...s.split(".").map(text), Buffer.from([0])]);
const zone = {
  // Cette banque dit qui peut écrire en son nom : personne d'ici.
  "banque.example": { [TXT]: text("v=spf1 -all") },
  "_dmarc.banque.example": { [TXT]: text("v=DMARC1; p=quarantine") },
  "journal.example": { [TXT]: text("v=spf1 ip4:127.0.0.1 ip6:::1 -all") },
  "_dmarc.journal.example": { [TXT]: text("v=DMARC1; p=reject") },
  // Un voisin éteint : le port 25 de cette adresse ne répond pas.
  "eteint.example": { [MX]: Buffer.concat([Buffer.from([0, 10]), name("mx.eteint.example")]) },
  "mx.eteint.example": { [A]: Buffer.from([127, 0, 0, 77]) },
};
const dns = createSocket("udp4");
dns.on("message", (q, from) => {
  let at = 12;
  const labels = [];
  while (q[at]) { labels.push(q.toString("latin1", at + 1, at + 1 + q[at])); at += q[at] + 1; }
  const type = q.readUInt16BE(at + 1), records = zone[labels.join(".").toLowerCase()], data = records?.[type];
  const head = Buffer.from(q.subarray(0, 12));
  head.writeUInt16BE(records ? 0x8180 : 0x8183, 2);
  head.writeUInt16BE(1, 4); head.writeUInt16BE(data ? 1 : 0, 6); head.writeUInt32BE(0, 8);
  const answer = Buffer.alloc(12);
  answer.writeUInt16BE(0xc00c, 0); answer.writeUInt16BE(type, 2); answer.writeUInt16BE(1, 4); answer.writeUInt32BE(60, 6); answer.writeUInt16BE(data?.length ?? 0, 10);
  dns.send(Buffer.concat([head, q.subarray(12, at + 5), ...(data ? [answer, data] : [])]), from.port, from.address);
});
await new Promise((r) => dns.bind(port + 1, "127.0.0.1", r));

for (const sql of ["DROP DATABASE IF EXISTS pli_e2e WITH (FORCE)", "CREATE DATABASE pli_e2e"]) execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/pli.jar", import.meta.url))], {
  stdio: "inherit",
  env: {
    ...process.env, DATABASE_URL: `jdbc:postgresql://${admin.host}/pli_e2e`, DATABASE_USER: admin.username, DATABASE_PASSWORD: admin.password, DEMO_DATA: "true",
    SMTP_PORT: String(port + 10), SUBMISSION_PORT: String(port + 20), SUBMISSIONS_PORT: String(port + 30), IMAP_PORT: String(port + 40), IMAPS_PORT: String(port + 50),
    DNS_SERVER: `127.0.0.1:${port + 1}`, ALLOW_PRIVATE_NETWORK: "true", UNDO_SECONDS: "6",
  },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => { dns.close(); process.exit(code === 143 ? 0 : (code ?? 1)); });
