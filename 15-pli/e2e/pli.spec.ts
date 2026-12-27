import { arrive, compose, expect, letter, PASSWORD, row, signedIn, test } from "./outils";

test("la porte : mauvais mot de passe, entrée, sortie", async ({ page }) => {
  await page.goto("/");
  await page.getByLabel("Adresse").fill("sami@lesateliers.example");
  await page.getByLabel("Mot de passe").fill("rate-rate-rate");
  await page.getByRole("button", { name: "Se connecter" }).click();
  await expect(page.getByRole("alert")).toBeVisible();
  await page.getByLabel("Mot de passe").fill("demo-pli-2026");
  await page.getByRole("button", { name: "Se connecter" }).click();
  await expect(page.getByRole("heading", { name: "Réception" })).toBeVisible();
  await page.getByRole("button", { name: "Se déconnecter" }).click();
  await expect(page.getByLabel("Mot de passe")).toBeVisible();
  await page.goto("/administration");
  await expect(page.getByLabel("Mot de passe")).toBeVisible();
});

test("deux personnes s'écrivent : contact proposé, pièce jointe, réponse citée, fil réuni, sans recharger", async ({ person }) => {
  const [lou, max] = [await person("Lou Garnier"), await person("Max Okafor")];
  await lou.page.getByRole("button", { name: "Écrire", exact: true }).click();
  const c = compose(lou.page);
  await c.getByRole("combobox", { name: "À" }).fill(max.email);
  await c.getByLabel("Objet").fill("Clé de l'atelier — été 🌻");
  await c.getByLabel("Message").fill("Bonjour Max,\n\nLa clé est chez Zoé.\n.\nFin.");
  await c.getByLabel("Fichiers à joindre").setInputFiles({ name: "plan d'accès é.txt", mimeType: "text/plain", buffer: Buffer.from("à gauche\n") });
  await expect(c.getByText("plan d'accès é.txt")).toBeVisible();
  await c.getByRole("button", { name: "Envoyer" }).click();
  await expect(lou.page.getByText("Message envoyé.")).toBeVisible();

  await row(max.page, "Clé de l'atelier — été 🌻").getByRole("link").click({ timeout: 15_000 });
  const m = max.page.getByRole("region", { name: "Message de Lou Garnier" });
  await expect(m.getByText("La clé est chez Zoé.")).toBeVisible();
  const wait = max.page.waitForEvent("download");
  await m.getByRole("link", { name: /plan d'accès/ }).click();
  const file = await wait;
  expect(file.suggestedFilename()).toBe("plan d'accès é.txt");
  expect((await (await file.createReadStream()).toArray()).join("")).toBe("à gauche\n");

  await max.page.keyboard.press("r");
  const r = compose(max.page);
  await expect(r.getByRole("combobox", { name: "À" })).toHaveValue(`Lou Garnier <${lou.email}>`);
  await expect(r.getByLabel("Message")).toHaveValue(/Lou Garnier a écrit :\n> Bonjour Max,/);
  await max.page.keyboard.type("Merci, je passe demain.");
  await max.page.keyboard.press("Control+Enter");
  await row(lou.page, "Clé de l'atelier — été 🌻").getByText("Merci, je passe demain.").click({ timeout: 15_000 });
  await expect(lou.page.getByRole("region", { name: /^Message de/ })).toHaveCount(2);
  await expect(lou.page.getByRole("blockquote")).toHaveCount(0);
  await lou.page.getByRole("button", { name: "Voir la citation" }).click();
  await expect(lou.page.getByRole("blockquote")).toContainText("La clé est chez Zoé.");

  // La personne à qui l'on a écrit est proposée ensuite.
  await lou.page.keyboard.press("c");
  await compose(lou.page).getByRole("combobox", { name: "À" }).pressSequentially("max");
  await expect(lou.page.getByRole("listbox", { name: "Propositions" }).getByRole("option").first()).toContainText(max.email);
  await lou.page.keyboard.press("Enter");
  await expect(compose(lou.page).getByRole("combobox", { name: "À" })).toHaveValue(`Max Okafor <${max.email}>, `);
});

test("annuler un envoi rend le brouillon, et rien ne part", async ({ person }) => {
  const [lou, max] = [await person("Lou Garnier"), await person("Max Okafor")];
  await lou.page.keyboard.press("c");
  const c = compose(lou.page);
  await c.getByRole("combobox", { name: "À" }).fill(max.email);
  await c.getByLabel("Objet").fill("Trop vite");
  await c.getByLabel("Message").fill("Oups");
  await c.getByRole("button", { name: "Envoyer" }).click();
  await lou.page.getByRole("button", { name: "Annuler" }).click();
  await expect(compose(lou.page).getByLabel("Message")).toHaveValue("Oups");
  await expect(compose(lou.page).getByLabel("Objet")).toHaveValue("Trop vite");
  await lou.page.waitForTimeout(7000);
  await max.page.reload();
  await expect(max.page.getByText("Rien au courrier.")).toBeVisible();
});

test("un brouillon s'enregistre seul, avec son fichier, et se reprend", async ({ person }) => {
  const { page } = await person();
  await page.keyboard.press("c");
  const c = compose(page);
  await c.getByLabel("Objet").fill("Liste des courses");
  await c.getByLabel("Message").fill("Colle, fil de lin");
  await c.getByLabel("Fichiers à joindre").setInputFiles({ name: "liste.csv", mimeType: "text/csv", buffer: Buffer.from("colle;2\n") });
  await expect(c.getByText("Brouillon enregistré")).toBeVisible();
  // Dernière frappe, puis fermeture immédiate.
  await c.getByLabel("Message").fill("Colle, fil de lin, carton");
  await page.keyboard.press("Escape");
  await expect(c).toBeHidden();
  await page.getByRole("link", { name: /^Brouillons/ }).click();
  await expect(row(page, "Liste des courses")).toHaveCount(1);
  await row(page, "Liste des courses").getByRole("link").click();
  await expect(c.getByLabel("Message")).toHaveValue("Colle, fil de lin, carton");
  await expect(c.getByText("liste.csv")).toBeVisible();
  // Partir vers les réglages sans fermer ne perd rien.
  await c.getByLabel("Message").fill("Seulement du carton");
  await page.getByRole("link", { name: "Réglages" }).click();
  await page.getByRole("link", { name: /^Brouillons/ }).click();
  await row(page, "Liste des courses").getByText("Seulement du carton").click();
  await c.getByRole("button", { name: "Supprimer le brouillon" }).click();
  await expect(page.getByText("Ce dossier est vide.")).toBeVisible();
});

test("une adresse impossible est refusée sans rien perdre", async ({ person }) => {
  const { page } = await person();
  await page.keyboard.press("c");
  const c = compose(page);
  await c.getByLabel("Message").fill("Texte précieux");
  await c.getByRole("button", { name: "Envoyer" }).click();
  await expect(c.getByRole("alert")).toBeVisible();
  await c.getByRole("combobox", { name: "À" }).fill("pas une adresse");
  await c.getByRole("button", { name: "Envoyer" }).click();
  await expect(c.getByRole("alert")).toContainText("pas une adresse");
  await expect(c.getByLabel("Message")).toHaveValue("Texte précieux");
});

test("ranger au clavier et à la souris, avec annulation", async ({ person }) => {
  const { page, email } = await person();
  for (const s of ["Un", "Deux", "Trois"]) await arrive(email, letter(email, s, `Corps ${s}`));
  await expect(page.getByRole("checkbox", { name: /^Cocher/ })).toHaveCount(3);
  await page.keyboard.press("j");
  await expect(row(page, "Trois").getByRole("link")).toBeFocused();
  await page.keyboard.press("j");
  await page.keyboard.press("e");
  await expect(row(page, "Deux")).toBeHidden();
  await page.getByRole("button", { name: "Annuler" }).click();
  await expect(row(page, "Deux")).toBeVisible();

  await row(page, "Un").getByRole("checkbox").check();
  await row(page, "Trois").getByRole("checkbox").check();
  await page.getByRole("button", { name: "Jeter" }).click();
  await expect(page.getByRole("checkbox", { name: /^Cocher/ })).toHaveCount(1);
  await page.getByRole("link", { name: "Corbeille" }).click();
  await expect(page.getByRole("checkbox", { name: /^Cocher/ })).toHaveCount(2);
  await page.getByRole("button", { name: "Vider" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Vider" }).click();
  await expect(page.getByText("Ce dossier est vide.")).toBeVisible();

  await page.getByRole("link", { name: /^Réception/ }).click();
  await row(page, "Deux").getByRole("button", { name: /Suivre/ }).click();
  await expect(row(page, "Deux").getByRole("button", { name: /Suivre/ })).toHaveAttribute("aria-pressed", "true");
  await row(page, "Deux").getByRole("link").click();
  await expect(page.getByRole("link", { name: "Réception", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Marquer non lu" }).click();
  await expect(page.getByRole("link", { name: "Réception 1 non lu" })).toBeVisible();
});

test("un message piégé ne s'exécute pas, et ses images attendent l'accord", async ({ person }) => {
  const { page, email } = await person();
  const asked: string[] = [];
  await page.context().route(/pisteur\.example/, (r) => { asked.push(r.request().url()); return r.fulfill({ contentType: "image/png", body: "" }); });
  page.on("dialog", (d) => { asked.push(`alerte ${d.message()}`); void d.dismiss(); });
  await arrive(email, letter(email, "Promotion", `<h1>Bonjour</h1><script>alert(1)</script><img src=x onerror="alert(2)"><a href="javascript:alert(3)">Cliquer</a><style>@import url(http://pisteur.example/s.css); body{background:url(http://pisteur.example/f.png)}</style><img src="http://pisteur.example/vu.png" alt="Affiche">`, { type: "text/html" }));
  await row(page, "Promotion").getByRole("link").click();
  const frame = page.frameLocator("iframe");
  await expect(frame.getByRole("heading", { name: "Bonjour" })).toBeVisible();
  await frame.getByText("Cliquer").click();
  await page.waitForTimeout(300);
  expect(asked).toEqual([]);
  await page.getByRole("button", { name: "Afficher", exact: true }).click();
  await expect.poll(() => asked).toContain("http://pisteur.example/vu.png");
  expect(asked.filter((a) => a.startsWith("alerte"))).toEqual([]);
});

test("un faux message de la banque va aux indésirables et le dit", async ({ person }) => {
  const { page, email } = await person();
  await arrive(email, letter(email, "Compte bloqué", "Cliquez vite : http://voleur.example/.", { from: "Votre banque <alerte@banque.example>" }), "robot@voleur.example");
  await page.getByRole("link", { name: "Indésirables 1 non lu" }).click();
  await row(page, "Compte bloqué").getByRole("link").click();
  await expect(page.getByText("Expéditeur douteux.")).toBeVisible();
  await page.getByRole("button", { name: "Ce n'est pas indésirable" }).click();
  await page.getByRole("link", { name: /^Réception/ }).click();
  await expect(row(page, "Compte bloqué")).toBeVisible();
});

test("chercher avec des mots et des opérateurs", async ({ person }) => {
  const { page, email } = await person();
  await arrive(email, letter(email, "Devis toiture", "Le devis de l'été, révisé."));
  await arrive(email, letter(email, "Autre chose", "Sans rapport"));
  await page.keyboard.press("/");
  await page.keyboard.type("de:journal ete revise");
  await page.keyboard.press("Enter");
  await expect(row(page, "Devis toiture")).toBeVisible();
  await expect(row(page, "Autre chose")).toBeHidden();
  await row(page, "Devis toiture").getByRole("link").click();
  await expect(page.getByRole("heading", { name: "Devis toiture" })).toBeVisible();
  await page.goBack();
  await page.getByRole("searchbox").fill("introuvable");
  await page.keyboard.press("Enter");
  await expect(page.getByText("Aucun message trouvé.")).toBeVisible();
});

test("dossiers et règles : le courrier se range seul", async ({ person }) => {
  const { page, email } = await person();
  await page.goto("/reglages/dossiers");
  await page.getByLabel("Nom").fill("Presse");
  await page.getByRole("button", { name: "Créer" }).click();
  await expect(page.getByRole("link", { name: "Presse" })).toBeVisible();
  await page.getByRole("link", { name: "Règles" }).click();
  await page.getByLabel("contient").fill("journal.example");
  await page.getByLabel("Ranger dans").selectOption("Presse");
  await page.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByText("ranger dans « Presse »")).toBeVisible();
  await arrive(email, letter(email, "Numéro 12", "À la une"));
  await page.getByRole("link", { name: "Presse 1 non lu" }).click();
  await expect(row(page, "Numéro 12")).toBeVisible();
  await page.goto("/reglages/dossiers");
  await page.getByRole("button", { name: "Renommer Presse" }).click();
  await page.getByLabel("Nouveau nom").fill("Journaux");
  await page.getByRole("dialog").getByRole("button", { name: "Renommer" }).click();
  await page.getByRole("button", { name: "Supprimer Journaux" }).click();
  await expect(page.getByText("Ses messages (1) seront supprimés")).toBeVisible();
  await page.getByRole("dialog").getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByText("Vous n'avez pas encore de dossier.")).toBeVisible();
});

test("absence : la réponse part une fois", async ({ person }) => {
  const [lou, max] = [await person("Lou Garnier"), await person("Max Okafor")];
  await lou.page.goto("/reglages/absence");
  await lou.page.getByLabel("Répondre à ma place").check();
  await lou.page.getByLabel("Dernier jour d'absence").fill(new Date(Date.now() + 5 * 86_400_000).toISOString().slice(0, 10));
  await lou.page.getByLabel("Réponse", { exact: true }).fill("Je reviens lundi.");
  await lou.page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(lou.page.getByText("Enregistré.")).toBeVisible();
  for (const text of ["Première", "Seconde"]) await max.page.request.post("/api/send", { data: { to: lou.email, cc: "", bcc: "", subject: text, text, attachments: [] } });
  await expect(max.page.getByText("Je reviens lundi.")).toBeVisible({ timeout: 15_000 });
  await lou.page.getByRole("link", { name: "Réception 2 non lus" }).click();
  await expect(max.page.getByRole("checkbox", { name: /^Cocher/ })).toHaveCount(1);
});

test("mot de passe : le changer ferme les autres sessions", async ({ person, browser, baseURL }) => {
  const { page, email } = await person();
  const other = await signedIn(browser, baseURL!, email, PASSWORD);
  await page.goto("/reglages/mot-de-passe");
  await page.getByLabel("Mot de passe actuel").fill(PASSWORD);
  await page.getByLabel("Nouveau mot de passe").fill("un-tout-autre-secret");
  await page.getByLabel("Encore une fois").fill("un-tout-autre-secre");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("alert")).toContainText("différents");
  await page.getByLabel("Encore une fois").fill("un-tout-autre-secret");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByText("Mot de passe changé.")).toBeVisible();
  await other.goto("/");
  await expect(other.getByLabel("Mot de passe")).toBeVisible();
  await other.context().close();
});

test("administrer : compte, adresse partagée, DNS, envoi bloqué", async ({ browser, baseURL, person }, info) => {
  const { page: nobody } = await person();
  await nobody.goto("/administration");
  await expect(nobody.getByRole("heading", { name: "Réception" })).toBeVisible();
  const page = await signedIn(browser, baseURL!, "nora@lesateliers.example", "demo-pli-2026"), tag = `${info.repeatEachIndex}${Date.now().toString(36)}`;
  await page.goto("/administration");
  await page.getByLabel("Nom").fill(`Ida ${tag}`);
  await page.getByLabel("Adresse").fill(`ida-${tag}@lesateliers.example`);
  await page.getByLabel("Mot de passe provisoire").fill(PASSWORD);
  await page.getByRole("button", { name: "Créer" }).click();
  await expect(page.getByText(`Ida ${tag}`)).toBeVisible();
  await page.getByRole("link", { name: "Adresses" }).click();
  await page.getByLabel("Adresse").fill(`presse-${tag}@lesateliers.example`);
  await page.getByLabel("Arrive chez").selectOption(`ida-${tag}@lesateliers.example`);
  await page.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByText(`presse-${tag}@lesateliers.example`)).toBeVisible();

  const ida = await signedIn(browser, baseURL!, `ida-${tag}@lesateliers.example`, PASSWORD);
  await arrive(`presse-${tag}@lesateliers.example`, letter("presse", "Par l'alias", "Bonjour"));
  await ida.goto("/");
  await row(ida, "Par l'alias").getByRole("link").click();
  await ida.request.post("/api/send", { data: { to: `x-${tag}@eteint.example`, cc: "", bcc: "", subject: "Loin", text: "?", attachments: [] } });
  await page.getByRole("link", { name: "Envois en attente" }).click();
  await expect(async () => { await page.reload(); await expect(page.getByText(`x-${tag}@eteint.example`)).toBeVisible({ timeout: 1000 }); }).toPass({ timeout: 20_000 });
  await page.getByRole("button", { name: `Abandonner x-${tag}@eteint.example` }).click();
  await expect(page.getByText(`x-${tag}@eteint.example`)).toBeHidden();

  await page.getByRole("link", { name: "Domaines" }).click();
  await page.getByLabel("Nom").fill(`d${tag}.example`);
  await page.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByRole("region", { name: `DNS de d${tag}.example` }).getByText("À publier")).toHaveCount(4);
  await page.getByRole("button", { name: `Supprimer d${tag}.example` }).click();
  await expect(page.getByRole("button", { name: `DNS de d${tag}.example` })).toBeHidden();

  await page.getByRole("link", { name: "Comptes" }).click();
  await page.getByRole("button", { name: `Supprimer Ida ${tag}` }).click();
  await page.getByRole("button", { name: "Supprimer le compte" }).click();
  await expect(page.getByRole("listitem").filter({ hasText: `Ida ${tag}` })).toHaveCount(0);
  await ida.reload();
  await expect(ida.getByLabel("Mot de passe")).toBeVisible();
  await ida.context().close();
  await page.context().close();
});

test("sur un téléphone : menu, lecture, retour, écriture", async ({ person }) => {
  const { page, email } = await person();
  await page.setViewportSize({ width: 390, height: 780 });
  await arrive(email, letter(email, "Petit écran", `Un mot ${"très".repeat(60)} long`));
  await row(page, "Petit écran").getByRole("link").click();
  await expect(page.getByRole("heading", { name: "Petit écran" })).toBeInViewport();
  expect(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(0);
  await page.getByRole("button", { name: "Revenir à la liste" }).click();
  await page.getByRole("button", { name: "Écrire", exact: true }).click();
  await page.getByRole("button", { name: "Fermer et garder le brouillon" }).click();
  await page.getByRole("button", { name: "Dossiers" }).click();
  await page.getByRole("link", { name: "Envoyés" }).click();
  await expect(page.getByRole("heading", { name: "Envoyés" })).toBeVisible();
});

test("la liste s'allonge par pages, sans répéter ni oublier", async ({ person }) => {
  const { page, email } = await person();
  for (let i = 0; i < 6; i++) await Promise.all(Array.from({ length: 10 }, (_, j) => arrive(email, letter(email, `Lettre ${i * 10 + j}`, "x"))));
  await page.reload();
  await page.getByRole("button", { name: "Afficher la suite" }).click();
  await expect(page.getByRole("checkbox", { name: /^Cocher/ })).toHaveCount(60);
  expect(new Set(await page.getByRole("checkbox", { name: /^Cocher/ }).evaluateAll((l) => l.map((x) => x.getAttribute("aria-label")))).size).toBe(60);
});
