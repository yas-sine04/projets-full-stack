import { createHmac } from "node:crypto";
import { type Browser, expect, type Page, test } from "@playwright/test";

const JOURNAL = "http://localhost:9000/", NOTES = "http://localhost:9000/notes", PASSWORD = "une phrase bien à moi";
const ADMIN = "demo@demo.test", ADMIN_PASSWORD = "demo-sesame-2026";

async function signIn(page: Page, email: string, password: string) {
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByLabel("Mot de passe").fill(password);
  await page.getByRole("button", { name: "Continuer" }).click();
}

/** Invite une personne et la laisse choisir son mot de passe, dans son propre navigateur. */
async function invite(browser: Browser, first: string, group?: string) {
  const name = `${first} ${crypto.randomUUID().slice(0, 6)}`, email = `${name.toLowerCase().replace(" ", ".")}@demo.test`;
  const admin = await (await browser.newContext({ locale: "fr-FR" })).newPage();
  await admin.goto("/admin/personnes");
  await signIn(admin, ADMIN, ADMIN_PASSWORD);
  const form = admin.locator("section").filter({ hasText: "Inviter une personne" });
  await form.getByLabel("Nom").fill(name);
  await form.getByLabel("Adresse e-mail").fill(email);
  if (group) await form.getByLabel(group).check();
  await form.getByRole("button", { name: "Créer l'invitation" }).click();
  const link = await admin.getByLabel("Lien").inputValue();
  const context = await browser.newContext({ locale: "fr-FR" }), page = await context.newPage();
  await page.goto(link);
  await expect(page.getByRole("heading", { name: `Bienvenue, ${name}` })).toBeVisible();
  await page.getByLabel("Mot de passe").fill(PASSWORD);
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("heading", { name: "Sécurité" })).toBeVisible();
  return { name, email, page, context, admin };
}

/** Un lecteur d'empreintes imaginaire, fourni par Chromium. */
async function fingerprint(page: Page) {
  const cdp = await page.context().newCDPSession(page);
  await cdp.send("WebAuthn.enable");
  await cdp.send("WebAuthn.addVirtualAuthenticator", { options: { protocol: "ctap2", transport: "internal", hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true } });
}

async function addPasskey(page: Page) {
  await page.getByLabel("Nom de la clé").fill("Mon portable");
  await page.getByRole("button", { name: "Ajouter une clé" }).click();
  await expect(page.getByText("Votre compte est bien protégé.")).toBeVisible();
}

function totp(secret: string, shift = 0) {
  const bits = [...secret].map((c) => "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toString(2).padStart(5, "0")).join("");
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => Number.parseInt(b, 2)));
  const step = Buffer.alloc(8);
  step.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000) + shift));
  const h = createHmac("sha1", key).update(step).digest();
  return String((h.readUInt32BE(h.at(-1)! & 15) & 0x7fffffff) % 1_000_000).padStart(6, "0");
}

test("entrer dans une application, puis se déconnecter de partout", async ({ browser }) => {
  const { name, page, context } = await invite(browser, "Lou");
  await page.goto(JOURNAL);
  await page.getByRole("link", { name: "Se connecter avec Sésame" }).click();
  // Déjà connecté : seul l'accord est demandé, et une seule fois.
  await expect(page.getByRole("heading", { name: "Laisser entrer Journal interne ?" })).toBeVisible();
  await expect(page.getByText("Voir les groupes dont vous faites partie")).toBeVisible();
  await page.getByRole("button", { name: "Autoriser" }).click();
  await expect(page.getByText(`Bonjour ${name}.`)).toBeVisible();
  // Se déconnecter depuis Sésame prévient le journal, qui oublie la personne.
  const other = await context.newPage();
  await other.goto("/applications");
  await expect(other.getByRole("heading", { name: "Journal interne" })).toBeVisible();
  await other.getByRole("button", { name: "Se déconnecter" }).click();
  await expect(other.getByRole("heading", { name: "Connexion" })).toBeVisible();
  await expect(async () => { await page.goto(JOURNAL); await expect(page.getByText("Personne n'est connecté.")).toBeVisible({ timeout: 500 }); }).toPass();
});

test("refuser l'accès, puis partir par l'application", async ({ page, browser }) => {
  const { email } = await invite(browser, "Max");
  await page.goto(JOURNAL);
  await page.getByRole("link", { name: "Se connecter avec Sésame" }).click();
  await signIn(page, email, "pas le bon mot");
  await expect(page.getByRole("alert")).toHaveText("Adresse ou mot de passe incorrect.");
  await signIn(page, email, PASSWORD);
  await page.getByRole("button", { name: "Refuser" }).click();
  await expect(page.getByText("Connexion refusée")).toBeVisible();
  await page.goto(JOURNAL);
  await page.getByRole("link", { name: "Se connecter avec Sésame" }).click();
  await page.getByRole("button", { name: "Autoriser" }).click();
  await page.getByRole("link", { name: "Se déconnecter" }).click();
  await expect(page.getByText("Personne n'est connecté.")).toBeVisible();
  expect(new URL(page.url()).origin + "/").toBe(JOURNAL);
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "Connexion" })).toBeVisible();
});

test("une clé d'accès suffit, et protège les réglages d'un mot de passe volé", async ({ browser }) => {
  const { email, page } = await invite(browser, "Nour");
  await fingerprint(page);
  await addPasskey(page);
  await page.getByRole("button", { name: "Se déconnecter" }).click();
  await page.getByRole("button", { name: "Utiliser une clé d'accès" }).click();
  await expect(page.getByText("Mon portable")).toBeVisible();
  await page.getByRole("button", { name: "Se déconnecter" }).click();
  await signIn(page, email, PASSWORD);
  await page.getByLabel("Nouveau mot de passe").fill("une autre phrase à moi");
  await page.getByRole("button", { name: "Changer" }).click();
  // Le mot de passe seul ne suffit pas : une confirmation s'ouvre, puis le geste reprend tout seul.
  const dialog = page.getByRole("dialog", { name: "Confirmez que c'est bien vous" });
  await dialog.getByRole("button", { name: "Utiliser une clé d'accès" }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByText("Mot de passe changé.")).toBeVisible();
});

test("application de codes et code de secours", async ({ browser }) => {
  const { email, page } = await invite(browser, "Ody");
  await page.getByRole("button", { name: "Mettre en place" }).click();
  await expect(page.getByRole("img", { name: "Code à scanner" })).toBeVisible();
  const secret = (await page.getByText("Sans appareil photo").locator(".code").innerText()).replaceAll(" ", "");
  await page.getByLabel("Code affiché").fill(totp(secret));
  await page.getByRole("button", { name: "Activer" }).click();
  await expect(page.locator(".codes li")).toHaveCount(10);
  const codes = await page.locator(".codes li").allInnerTexts();
  await page.getByRole("button", { name: "Je les ai notés" }).click();
  await expect(page.getByText("Il vous reste 10 codes de secours.")).toBeVisible();
  for (const code of [totp(secret, 1), codes[0]!]) {
    await page.getByRole("button", { name: "Se déconnecter" }).click();
    await signIn(page, email, PASSWORD);
    await page.getByLabel("Code de votre application").fill(code);
    await page.getByRole("button", { name: "Vérifier" }).click();
    await expect(page.getByRole("heading", { name: "Sécurité" })).toBeVisible();
  }
  await expect(page.getByText("Il vous reste 9 codes de secours.")).toBeVisible();
});

test("application réservée à un groupe et à la double vérification", async ({ browser }) => {
  const outsider = await invite(browser, "Pim");
  await outsider.page.goto(NOTES);
  await outsider.page.getByRole("link", { name: "Se connecter avec Sésame" }).click();
  await expect(outsider.page.getByRole("heading", { name: "Accès réservé" })).toBeVisible();
  const { name, page, context } = await invite(browser, "Queenie", "Comptabilité");
  await page.goto(NOTES);
  await page.getByRole("link", { name: "Se connecter avec Sésame" }).click();
  await expect(page.getByRole("heading", { name: "Une protection de plus" })).toBeVisible();
  const [tab] = await Promise.all([context.waitForEvent("page"), page.getByRole("link", { name: "Protéger mon compte" }).click()]);
  await fingerprint(tab);
  await addPasskey(tab);
  await page.getByRole("button", { name: "C'est fait" }).click();
  await expect(page.getByText(`Bonjour ${name}.`)).toBeVisible();
  await expect(page.getByText("groupes : Comptabilité")).toBeVisible();
});

test("raccorder un appareil sans navigateur", async ({ browser, request }) => {
  const { page } = await invite(browser, "Rey");
  const asked = await (await request.post("/oauth/device", { form: { client_id: "terminal", scope: "openid email" } })).json();
  const poll = () => request.post("/oauth/token", { form: { client_id: "terminal", grant_type: "urn:ietf:params:oauth:grant-type:device_code", device_code: asked.device_code } });
  expect((await (await poll()).json()).error).toBe("authorization_pending");
  await page.goto("/appareil");
  await page.getByLabel("Code affiché par l'appareil").fill(asked.user_code.toLowerCase());
  await page.getByRole("button", { name: "Continuer" }).click();
  await expect(page.getByText(asked.user_code)).toBeVisible();
  await page.getByRole("button", { name: "Connecter l'appareil" }).click();
  await expect(page.getByRole("heading", { name: "Appareil connecté" })).toBeVisible();
  expect((await (await poll()).json()).token_type).toBe("Bearer");
});

test("raccorder une application et couper un compte", async ({ browser }) => {
  const { name, email, page, admin } = await invite(browser, "Sol");
  await admin.getByRole("link", { name: "Applications raccordées" }).click();
  const app = `Wiki ${crypto.randomUUID().slice(0, 6)}`;
  await admin.getByLabel("Nom", { exact: true }).fill(app);
  await admin.getByLabel("Adresses de retour").fill("http://pas-sur.exemple.fr/");
  await admin.getByRole("button", { name: "Raccorder", exact: true }).click();
  await expect(admin.getByRole("alert")).toContainText("https est obligatoire");
  await admin.getByLabel("Adresses de retour").fill("https://wiki.exemple.fr/retour");
  await admin.getByRole("button", { name: "Raccorder", exact: true }).click();
  await expect(admin.getByLabel("Secret", { exact: true })).toHaveValue(/^[\w-]{43}$/);
  await expect(admin.getByRole("heading", { name: app })).toBeVisible();
  await admin.getByRole("link", { name: "Personnes" }).click();
  await admin.getByRole("button", { name: `Modifier ${name}` }).click();
  await admin.getByLabel("Compte désactivé").check();
  await admin.getByRole("button", { name: "Enregistrer" }).click();
  await expect(admin.getByRole("listitem").filter({ hasText: email })).toContainText("Désactivé");
  await page.reload();
  await expect(page.getByRole("heading", { name: "Connexion" })).toBeVisible();
  await signIn(page, email, PASSWORD);
  await expect(page.getByRole("alert")).toHaveText("Adresse ou mot de passe incorrect.");
});
