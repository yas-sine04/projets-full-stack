// Ce qui se calcule sans écran.

export type Address = { name: string | null; email: string };
export type Folder = { id: number; name: string; role: string | null; total: number; unread: number };
export type Thread = { id: number; subject: string; people: Address[]; recipients: string; snippet: string; at: number; count: number; unread: boolean; starred: boolean; attachments: boolean; draft: number | null; folders: number[] };
export type Attachment = { part: string; name: string; type: string; size: number };
export type Trust = { spf: string; dkim: string[]; dmarc: string; domain: string };
export type Message = {
  id: number; folder: number; role: string | null; read: boolean; starred: boolean; answered: boolean; at: number; subject: string; from: Address; to: Address[]; cc: Address[]; bcc: Address[]; replyTo: Address[];
  text: string; html: boolean; remote: boolean; images: boolean; attachments: Attachment[]; trust: Trust | null; leaving: boolean; problem: string | null;
};
export type Settings = { name: string; signature: string; awayUntil: number | null; awaySubject: string; awayText: string; addresses: string[]; host: string; ports: { imap: number; imaps: number; submission: number; submissions: number } };
export type Me = { email: string; name: string; admin: boolean };

export const label = (a: Address) => a.name || a.email;
/** Une adresse prête à être relue par le serveur : un nom avec une virgule prend des guillemets. */
export const written = (a: Address) => (!a.name ? a.email : `${/^[\p{L}\p{N} '’-]+$/u.test(a.name) ? a.name : `"${a.name.replace(/["\\]/g, "\\$&")}"`} <${a.email}>`);

export function initials(name: string) {
  const words = name.replace(/@.*/, "").split(/[\s._-]+/).filter((w) => /[\p{L}\p{N}]/u.test(w));
  return ((words[0]?.match(/[\p{L}\p{N}]/u)?.[0] ?? "?") + (words.length > 1 ? (words.at(-1)!.match(/[\p{L}\p{N}]/u)?.[0] ?? "") : "")).toUpperCase();
}
/** Toujours la même encre pour la même adresse. */
export function ink(email: string) {
  let h = 0;
  for (const c of email.toLowerCase()) h = (h * 31 + c.codePointAt(0)!) >>> 0;
  return h % 8;
}

export function shortDate(at: number, now = Date.now()) {
  const d = new Date(at), today = new Date(now);
  if (d.toDateString() === today.toDateString()) return d.toLocaleTimeString("fr-FR", { hour: "2-digit", minute: "2-digit" });
  return d.toLocaleDateString("fr-FR", d.getFullYear() === today.getFullYear() ? { day: "numeric", month: "short" } : { day: "2-digit", month: "2-digit", year: "numeric" });
}
export const longDate = (at: number) => new Date(at).toLocaleString("fr-FR", { weekday: "short", day: "numeric", month: "long", year: "numeric", hour: "2-digit", minute: "2-digit" });
export function size(n: number) {
  if (n < 1000) return `${n} o`;
  return n < 1_000_000 ? `${Math.round(n / 1000)} ko` : `${(n / 1_000_000).toLocaleString("fr-FR", { maximumFractionDigits: 1 })} Mo`;
}

// Répondre

export type Draft = { draft: number | null; replyTo: number | null; from: string; to: string; cc: string; bcc: string; subject: string; text: string; attachments: { key: string; name: string; size: number; ref: { upload: string } | { message: number; part: string } }[] };
export const empty = (from: string, signature: string): Draft => ({ draft: null, replyTo: null, from, to: "", cc: "", bcc: "", subject: "", text: signed("", signature), attachments: [] });
const signed = (after: string, signature: string) => (signature.trim() ? `\n\n-- \n${signature.trim()}` : "") + after;

const prefixed = (subject: string, prefix: string, known: RegExp) => (known.test(subject) ? subject : `${prefix} ${subject}`.trim());
const mine = (me: string[]) => (a: Address) => me.some((m) => m.toLowerCase() === a.email.toLowerCase());
const unique = (list: Address[]) => list.filter((a, i) => list.findIndex((b) => b.email.toLowerCase() === a.email.toLowerCase()) === i);
const list = (l: Address[]) => l.map(written).join(", ");

export function reply(m: Message, all: boolean, me: string[], signature: string): Draft {
  const own = mine(me), others = (l: Address[]) => l.filter((a) => !own(a));
  // Répondre à son propre message, c'est écrire de nouveau à la même personne.
  const to = own(m.from) ? m.to : m.replyTo.length ? m.replyTo : [m.from];
  const wide = all && !own(m.from) ? unique([...to, ...others(m.to)]) : unique(to);
  const cc = all ? unique(others(m.cc)).filter((a) => !wide.some((b) => b.email.toLowerCase() === a.email.toLowerCase())) : [];
  const from = [...m.to, ...m.cc, m.from].find(own)?.email ?? me[0]!;
  const quote = `\n\nLe ${new Date(m.at).toLocaleString("fr-FR", { dateStyle: "long", timeStyle: "short" })}, ${label(m.from)} a écrit :\n${m.text.trimEnd().split("\n").map((l) => (l.startsWith(">") ? `>${l}` : `> ${l}`.trimEnd())).join("\n")}\n`;
  return { ...empty(from, ""), replyTo: m.id, to: list(wide), cc: list(cc), subject: prefixed(m.subject, "Re:", /^re\s*:/i), text: signed(quote, signature) };
}
export function forward(m: Message, me: string[], signature: string): Draft {
  const head = ["---------- Message transféré ----------", `De : ${written(m.from)}`, `Date : ${longDate(m.at)}`, `Objet : ${m.subject}`, `À : ${list(m.to)}`].join("\n");
  return { ...empty(me[0]!, ""), subject: prefixed(m.subject, "Tr:", /^(tr|fwd?)\s*:/i), text: signed(`\n\n${head}\n\n${m.text}`, signature), attachments: attached(m) };
}
export const attached = (m: Message): Draft["attachments"] => m.attachments.map((a) => ({ key: `${m.id}/${a.part}`, name: a.name, size: a.size, ref: { message: m.id, part: a.part } }));
export const reopen = (m: Message): Draft => ({ draft: m.id, replyTo: null, from: m.from.email, to: list(m.to), cc: list(m.cc), bcc: list(m.bcc), subject: m.subject, text: m.text.replace(/\n$/, ""), attachments: attached(m) });

/** Ce qui est tapé après la dernière virgule (hors guillemets) : c'est là que l'on propose des adresses. */
export function lastToken(value: string) {
  let quoted = false, at = 0;
  for (let i = 0; i < value.length; i++) { if (value[i] === '"' && value[i - 1] !== "\\") quoted = !quoted; else if (value[i] === "," && !quoted) at = i + 1; }
  return { before: value.slice(0, at), token: value.slice(at).trim() };
}
export const complete = (value: string, a: Address) => { const { before } = lastToken(value); return `${before}${before ? " " : ""}${written(a)}, `; };

// Lire

export type Block = { quoted: boolean; lines: string[] };
/** Sépare le texte neuf de celui que le message cite. */
export function blocks(text: string): Block[] {
  const out: Block[] = [];
  for (const line of text.replace(/\s+$/, "").split("\n")) {
    const quoted = line.startsWith(">"), last = out.at(-1);
    if (last && (last.quoted === quoted || (last.quoted && !line.trim()))) last.lines.push(line); else out.push({ quoted, lines: [line] });
  }
  // « Le 3 mars, Marie a écrit : » fait partie de la citation.
  for (let i = 1; i < out.length; i++) {
    if (!out[i]!.quoted) continue;
    const before = out[i - 1]!.lines, moved: string[] = [];
    while (before.length && !before.at(-1)!.trim()) moved.unshift(before.pop()!);
    if (/(a écrit|wrote)\s*:\s*$/i.test(before.at(-1) ?? "")) { moved.unshift(before.pop()!); if (/^(le|on) /i.test(before.at(-1) ?? "") && !/^(le|on) /i.test(moved[0]!)) moved.unshift(before.pop()!); out[i]!.lines.unshift(...moved); }
  }
  for (const { lines } of out) { while (lines.length && !lines[0]!.trim()) lines.shift(); while (lines.length && !lines.at(-1)!.trim()) lines.pop(); }
  return out.filter((b) => b.lines.length);
}
/** Les adresses web deviennent des liens. La ponctuation qui les suit n'en fait pas partie. */
export function links(text: string): (string | { href: string })[] {
  const out: (string | { href: string })[] = [];
  let at = 0;
  for (const m of text.matchAll(/https?:\/\/[^\s<>"]+/g)) {
    let href = m[0].replace(/[.,;:!?'»”]+$/, "");
    while (href.endsWith(")") && !href.includes("(")) href = href.slice(0, -1);
    if (m.index > at) out.push(text.slice(at, m.index));
    out.push({ href });
    at = m.index + href.length;
  }
  if (at < text.length) out.push(text.slice(at));
  return out;
}
