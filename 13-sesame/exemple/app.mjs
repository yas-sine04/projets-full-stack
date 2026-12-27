// Deux petites applications qui se connectent avec Sésame, grâce à une bibliothèque OpenID Connect du commerce.
// Leurs identifiants sont ceux des données de démonstration.
import { randomUUID } from "node:crypto";
import { createServer } from "node:http";
import { createRemoteJWKSet, jwtVerify } from "jose";
import * as oidc from "openid-client";

const issuer = process.env.SESAME_URL ?? "http://localhost:8090", port = Number(process.env.PORT ?? 9000), home = `http://localhost:${port}`;
const options = { execute: issuer.startsWith("http://localhost") ? [oidc.allowInsecureRequests] : [] };
const apps = {
  journal: { path: "/", name: "Journal interne", back: `${home}/retour`, config: await oidc.discovery(new URL(issuer), "journal", "demo-journal-secret", undefined, options) },
  notes: { path: "/notes", name: "Notes de frais", back: `${home}/notes/retour`, config: await oidc.discovery(new URL(issuer), "notes-de-frais", "demo-notes-secret", undefined, options) },
};
const keys = createRemoteJWKSet(new URL(apps.journal.config.serverMetadata().jwks_uri));
const visits = new Map(); // cookie → { pending, people }

const escape = (text) => String(text).replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`);
const page = (title, body) => `<!doctype html><html lang="fr"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>${title}</title><style>body{font:18px/1.6 system-ui;max-width:34rem;margin:12vh auto;padding:0 1rem}</style><h1>${title}</h1>${body}</html>`;

createServer(async (req, res) => {
  const url = new URL(req.url, home), app = url.pathname.startsWith("/notes") ? apps.notes : apps.journal;
  const go = (to) => res.writeHead(303, { location: String(to) }).end();
  const show = (status, title, body) => res.writeHead(status, { "content-type": "text/html; charset=utf-8" }).end(page(title, body));
  try {
    if (url.pathname === "/deconnexion-sesame" && req.method === "POST") {
      let body = "";
      for await (const chunk of req) body += chunk;
      const { payload } = await jwtVerify(new URLSearchParams(body).get("logout_token"), keys, { issuer, audience: "journal", typ: "logout+jwt" });
      for (const v of visits.values()) if (v.people.journal?.sid === payload.sid) delete v.people.journal;
      return res.writeHead(200).end();
    }
    let id = /(?:^|; )exemple=([\w-]+)/.exec(req.headers.cookie ?? "")?.[1];
    if (!visits.has(id)) { id = randomUUID(); visits.set(id, { pending: {}, people: {} }); res.setHeader("set-cookie", `exemple=${id}; Path=/; HttpOnly; SameSite=Lax`); }
    const visit = visits.get(id), key = app === apps.notes ? "notes" : "journal", action = url.pathname.split("/").at(-1);
    if (action === "entrer") {
      const verifier = oidc.randomPKCECodeVerifier(), state = oidc.randomState(), nonce = oidc.randomNonce();
      visit.pending[key] = { verifier, state, nonce };
      return go(oidc.buildAuthorizationUrl(app.config, { redirect_uri: app.back, scope: "openid profile email groups", code_challenge: await oidc.calculatePKCECodeChallenge(verifier), code_challenge_method: "S256", state, nonce }));
    }
    if (action === "retour") {
      const { verifier, state, nonce } = visit.pending[key] ?? {};
      const tokens = await oidc.authorizationCodeGrant(app.config, url, { pkceCodeVerifier: verifier, expectedState: state, expectedNonce: nonce, idTokenExpected: true });
      const claims = tokens.claims(), info = await oidc.fetchUserInfo(app.config, tokens.access_token, claims.sub);
      visit.people[key] = { name: info.name, email: info.email, groups: info.groups, amr: claims.amr, sid: claims.sid, token: tokens.id_token };
      return go(app.path);
    }
    if (action === "sortir") {
      const token = visit.people[key]?.token;
      delete visit.people[key];
      return go(oidc.buildEndSessionUrl(app.config, { post_logout_redirect_uri: `${home}/`, ...(token && { id_token_hint: token }) }));
    }
    const person = visit.people[key], base = app.path === "/" ? "" : app.path;
    return show(200, app.name, person ? `<p>Bonjour ${escape(person.name)}.</p><p>${escape(person.email)}, groupes : ${escape(person.groups.join(", ") || "aucun")}, preuve : ${escape(person.amr.join(" "))}</p><p><a href="${base}/sortir">Se déconnecter</a></p>` : `<p>Personne n'est connecté.</p><p><a href="${base}/entrer">Se connecter avec Sésame</a></p>`);
  } catch (e) {
    return show(400, app.name, `<p>Connexion refusée : ${escape(e.error_description ?? e.error ?? e.message)}</p><p><a href="${app.path}">Recommencer</a></p>`);
  }
}).listen(port, () => console.log(`Exemple prêt : ${home}/ et ${home}/notes`));
