import { expect, test, type Browser, type Page } from "@playwright/test";

const PASSWORD = "mot-de-passe-solide";
const unique = () => Math.random().toString(36).slice(2, 10);

// Une violation de la politique de sécurité ou une erreur de script fait échouer le scénario.
test.beforeEach(({ page }) => watch(page));
function watch(page: Page) {
  page.on("pageerror", (e) => { throw e; });
  page.on("console", (m) => { if (m.type() === "error" && !/status of 4\d\d/.test(m.text())) throw new Error(m.text()); });
}

/** Crée une organisation et renvoie l'adresse de son formulaire public. */
async function openDesk(page: Page) {
  await page.goto("/");
  await page.getByRole("link", { name: "Ouvrir un guichet" }).click();
  await page.getByLabel("Nom de l'organisation").fill("Atelier " + unique());
  await page.getByLabel("Votre nom").fill("Camille");
  await page.getByLabel("Adresse e-mail").fill(`${unique()}@example.test`);
  await page.getByLabel("Mot de passe").fill(PASSWORD);
  await page.getByRole("button", { name: "Ouvrir le guichet" }).click();
  await expect(page.getByRole("heading", { name: "Demandes" })).toBeVisible();
  return (await page.getByRole("link", { name: /^\/o\// }).getAttribute("href"))!;
}

async function ask(browser: Browser, form: string, subject: string, options = {}) {
  const page = await (await browser.newContext(options)).newPage();
  watch(page);
  await page.goto(form);
  await page.getByLabel("Votre nom").fill("Nadia");
  await page.getByLabel("Adresse e-mail").fill("nadia@example.test");
  await page.getByLabel("Sujet").fill(subject);
  await page.getByLabel("Votre demande").fill("Bonjour, " + subject);
  await page.getByRole("button", { name: "Envoyer la demande" }).click();
  await expect(page.getByText("Votre demande est enregistrée.")).toBeVisible();
  return page;
}

test("une demande, une réponse, puis une relance", async ({ page, browser }) => {
  const form = await openDesk(page);
  const client = await ask(browser, form, "Panne de batterie");
  await page.reload();
  await page.getByRole("link", { name: "Panne de batterie" }).click();
  await expect(page.getByText("Première réponse avant")).toBeVisible();
  await page.getByRole("button", { name: "Prendre la demande" }).click();
  await expect(page.getByLabel("Responsable")).toHaveValue(/\d+/);
  await page.getByText("Ajouter une note interne").click();
  await page.getByLabel("Note visible de l'équipe seulement").fill("À vérifier en stock");
  await page.getByRole("button", { name: "Enregistrer la note" }).click();
  await page.getByLabel("Répondre au demandeur").fill("Quelle référence ?");
  await page.getByRole("button", { name: "Envoyer la réponse" }).click();
  await expect(page.getByText("Délai suspendu")).toBeVisible();

  // Le demandeur voit la réponse sans recharger, mais pas la note.
  await expect(client.getByText("Quelle référence ?")).toBeVisible({ timeout: 25_000 });
  await expect(client.getByText("À vérifier en stock")).toHaveCount(0);
  await client.getByLabel("Ajouter un message").fill("BX-200");
  await client.getByRole("button", { name: "Envoyer" }).click();
  await expect(client.getByText("en cours de traitement")).toBeVisible();
  await page.reload();
  await expect(page.getByText("À résoudre avant")).toBeVisible();
  await client.context().close();
});

test("un message croisé n'efface pas la réponse en cours", async ({ page, browser }) => {
  const form = await openDesk(page);
  const client = await ask(browser, form, "Selle abîmée");
  await page.goto("/demandes/1");
  // Les rafraîchissements automatiques sont coupés : l'agent n'a pas encore vu la suite.
  await page.route("**/demandes/1", (route) => (route.request().headers()["hx-request"] ? route.abort() : route.continue()));
  await page.getByLabel("Répondre au demandeur").fill("Nous la remplaçons.");
  await client.getByLabel("Ajouter un message").fill("Finalement c'est réglé");
  await client.getByRole("button", { name: "Envoyer" }).click();
  await expect(client.getByText("Finalement c'est réglé")).toBeVisible();
  await page.getByRole("button", { name: "Envoyer la réponse" }).click();
  await expect(page.getByRole("alert")).toContainText("Un autre message est arrivé");
  await expect(page.getByText("Finalement c'est réglé")).toBeVisible();
  await expect(page.getByLabel("Répondre au demandeur")).toHaveValue("Nous la remplaçons.");
  await page.getByRole("button", { name: "Envoyer la réponse" }).click();
  await expect(page.locator("article.reply")).toContainText("Nous la remplaçons.");
  await client.context().close();
});

test("le fil se met à jour pendant la rédaction, sans toucher au brouillon", async ({ page, browser }) => {
  const form = await openDesk(page);
  const client = await ask(browser, form, "Roue voilée");
  await page.goto("/demandes/1");
  const draft = page.getByLabel("Répondre au demandeur");
  await draft.fill("Bonjour, je");
  await client.getByLabel("Ajouter un message").fill("Photo envoyée");
  await client.getByRole("button", { name: "Envoyer" }).click();
  await expect(page.getByText("Photo envoyée")).toBeVisible({ timeout: 20_000 });
  await expect(draft).toHaveValue("Bonjour, je");
  await expect(draft).toBeFocused();
  // Le message est maintenant affiché : la réponse part sans avertissement.
  await page.getByRole("button", { name: "Envoyer la réponse" }).click();
  await expect(page.locator("article.reply")).toContainText("Bonjour, je");
  await client.context().close();
});

test("la recherche suit la saisie et l'adresse se partage", async ({ page, browser }) => {
  const form = await openDesk(page);
  for (const subject of ["Problème de réseau", "Facture manquante"]) await (await ask(browser, form, subject)).context().close();
  await page.reload();
  await expect(page.getByRole("row")).toHaveCount(3);
  await page.getByLabel("Rechercher").pressSequentially("reseau", { delay: 40 });
  await expect(page.getByRole("row")).toHaveCount(2);
  await expect(page.getByRole("link", { name: "Problème de réseau" })).toBeVisible();
  await expect(page).toHaveURL(/q=reseau/);
  await page.reload();
  await expect(page.getByLabel("Rechercher")).toHaveValue("reseau");
  await expect(page.getByRole("row")).toHaveCount(2);
  await page.getByLabel("Rechercher").fill("");
  await page.getByLabel("Responsable").selectOption("Moi");
  await expect(page.getByText("Aucune demande ne correspond.")).toBeVisible();
});

test("inviter, puis désactiver un collègue", async ({ page, browser }) => {
  await openDesk(page);
  await page.getByRole("link", { name: "Équipe" }).click();
  await page.getByRole("button", { name: "Créer un lien d'invitation" }).click();
  const link = await page.locator(".secret").innerText();
  const alex = await (await browser.newContext()).newPage();
  await alex.goto(link);
  await alex.getByLabel("Votre nom").fill("Alex");
  await alex.getByLabel("Adresse e-mail").fill(`${unique()}@example.test`);
  await alex.getByLabel("Mot de passe").fill(PASSWORD);
  await alex.getByRole("button", { name: "Rejoindre l'équipe" }).click();
  await expect(alex.getByRole("heading", { name: "Demandes" })).toBeVisible();
  await expect(alex.getByRole("link", { name: "Réglages" })).toHaveCount(0);
  await page.reload();
  await page.getByRole("button", { name: "Désactiver Alex" }).click();
  await expect(page.getByRole("button", { name: "Réactiver Alex" })).toBeVisible();
  await alex.goto("/demandes");
  await expect(alex.getByRole("heading", { name: "Se connecter" })).toBeVisible();
  await alex.goto(link);
  await expect(alex.getByRole("heading", { name: "Page introuvable" })).toBeVisible();
  await alex.context().close();
});

test("les réglages signalent l'erreur et gardent la saisie", async ({ page }) => {
  await openDesk(page);
  await page.getByRole("link", { name: "Réglages" }).click();
  await page.getByRole("group", { name: "Samedi" }).getByLabel("Ouverture").fill("9h");
  await page.getByRole("button", { name: "Enregistrer les réglages" }).click();
  await expect(page.getByRole("alert")).toContainText("Samedi");
  await expect(page.getByRole("group", { name: "Samedi" }).getByLabel("Ouverture")).toHaveValue("9h");
  await page.getByRole("group", { name: "Samedi" }).getByLabel("Ouverture").fill("09:00");
  await page.getByRole("group", { name: "Samedi" }).getByLabel("Fermeture").fill("12:00");
  await page.getByRole("button", { name: "Enregistrer les réglages" }).click();
  await expect(page.getByText("Réglages enregistrés.")).toBeVisible();
});

test.describe("sans JavaScript", () => {
  test.use({ javaScriptEnabled: false });
  test("tout reste utilisable", async ({ page, browser }) => {
    const form = await openDesk(page);
    const client = await ask(browser, form, "Chaîne cassée", { javaScriptEnabled: false });
    await page.getByLabel("Rechercher").fill("chaine");
    await page.getByRole("button", { name: "Filtrer" }).click();
    await page.getByRole("link", { name: "Chaîne cassée" }).click();
    await page.getByLabel("Répondre au demandeur").fill("Passez quand vous voulez.");
    await page.getByLabel("Ensuite").selectOption("Marquer résolue");
    await page.getByRole("button", { name: "Envoyer la réponse" }).click();
    await expect(page.locator("article.reply")).toContainText("Passez quand vous voulez.");
    await client.reload();
    await expect(client.getByText("Passez quand vous voulez.")).toBeVisible();
    await client.context().close();
  });
});
