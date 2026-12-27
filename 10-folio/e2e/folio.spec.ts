import { readFileSync } from "node:fs";
import { type Browser, expect, type Page, test } from "@playwright/test";

async function join(page: Page, name: string) {
  const email = `p-${crypto.randomUUID()}@exemple.test`;
  await page.goto("/");
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Votre nom").fill(name);
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByLabel(/^Mot de passe/).fill("mot-de-passe-solide");
  await page.locator("form button.primary").click();
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
  return email;
}

async function book(page: Page, name: string, year = "2025") {
  await page.getByLabel("Nom").fill(name);
  await page.getByLabel("Premier jour").fill(`${year}-01-01`);
  await page.getByLabel("Dernier jour").fill(`${year}-12-31`);
  await page.getByRole("button", { name: "Créer" }).click();
  await expect(page.getByRole("heading", { name, level: 1 })).toBeVisible();
}

const tab = (page: Page, name: string) => page.getByRole("navigation", { name: "Comptabilité" }).getByRole("link", { name }).click();

/** Dépense ou recette par la saisie guidée, déjà ouverte. */
async function guided(page: Page, v: { income?: boolean; day: string; label: string; total: string; account: string; rate?: string; payment?: string; piece?: string }) {
  if (v.income) await page.getByLabel("Recette").check();
  await page.getByLabel("Date").fill(v.day);
  await page.getByLabel("Libellé").fill(v.label);
  if (v.piece) await page.getByLabel("Pièce").fill(v.piece);
  await page.getByLabel("Total payé").fill(v.total);
  await page.getByRole("combobox", { name: "TVA" }).selectOption({ label: v.rate ?? "Sans TVA" });
  await page.getByLabel(/^Nature/).fill(v.account);
  if (v.payment) await page.getByRole("combobox", { name: /^(Payé avec|Reçu sur)/ }).selectOption(v.payment);
  await page.getByRole("button", { name: "Enregistrer le brouillon" }).click();
  await expect(page.getByText(`Brouillon enregistré : ${v.label}`)).toBeVisible();
}

const openGuided = (page: Page) => page.getByRole("button", { name: "Saisir une dépense ou une recette" }).click();

test("saisir, valider, lire le résultat et le bilan", async ({ page }) => {
  await join(page, "Camille");
  await book(page, "Atelier");
  await openGuided(page);
  await guided(page, { income: true, day: "2025-03-01", label: "Vente de chaises", total: "1 200", rate: "20 %", account: "707" });
  await guided(page, { day: "2025-03-05", label: "Papeterie", total: "60,00", rate: "20 %", account: "6064" });
  await page.getByRole("button", { name: "Tout valider" }).click();
  await expect(page.getByText("à valider")).toHaveCount(0);
  await expect(page.getByRole("listitem").filter({ hasText: "Vente de chaises" })).toContainText("1 000,00");
  await tab(page, "Bilan et résultat");
  await expect(page.getByText("Bénéfice 950,00")).toBeVisible();
  const totals = page.getByRole("row", { name: /^Total/ });
  await expect(totals.nth(2)).toHaveText("Total1 150,00");
  await expect(totals.nth(3)).toHaveText("Total1 150,00");
  await page.getByRole("button", { name: "Contrôler les écritures" }).click();
  await expect(page.getByText("2 écritures intactes")).toBeVisible();
});

test("écriture complète : équilibre, correction et annulation", async ({ page }) => {
  await join(page, "Noé");
  await book(page, "Écritures");
  await page.getByRole("button", { name: "Saisir une écriture complète" }).click();
  await page.getByLabel("Date").fill("2025-02-01");
  await page.getByLabel("Libellé", { exact: true }).fill("Achat d'un ordinateur");
  await page.getByLabel("Compte, ligne 1").fill("2183");
  await page.getByLabel("Débit, ligne 1").fill("900,00");
  await expect(page.getByRole("status").filter({ hasText: "écart de" })).toContainText("900,00");
  await page.getByLabel("Compte, ligne 2").fill("512");
  await page.getByLabel("Crédit, ligne 2").focus();
  await expect(page.getByLabel("Crédit, ligne 2")).toHaveValue("900,00");
  await page.getByLabel("Crédit, ligne 2").fill("90");
  await page.getByRole("button", { name: "Enregistrer le brouillon" }).click();
  await page.getByRole("button", { name: "Valider" }).click();
  await expect(page.getByRole("alert")).toContainText("n'est pas équilibrée");

  await page.getByRole("link", { name: "Achat d'un ordinateur" }).click();
  await page.getByRole("button", { name: "Modifier" }).click();
  await page.getByLabel("Crédit, ligne 2").fill("900");
  await page.getByRole("button", { name: "Enregistrer le brouillon" }).click();
  await page.getByRole("button", { name: "Valider" }).click();
  await expect(page.getByRole("button", { name: "Modifier" })).toHaveCount(0);
  await page.getByRole("button", { name: "Annuler cette écriture" }).click();
  await page.getByLabel("Date de l'annulation").fill("2025-02-02");
  await page.getByRole("button", { name: "Créer l'écriture inverse" }).click();
  await expect(page.getByRole("heading", { name: "Annulation : Achat d'un ordinateur" })).toBeVisible();
  await tab(page, "Comptes");
  await expect(page.getByRole("row", { name: /2183/ })).toContainText("0,00");
});

test("rapprocher la banque jusqu'au solde annoncé", async ({ page }) => {
  await join(page, "Inès");
  await book(page, "Banque");
  await openGuided(page);
  await guided(page, { income: true, day: "2025-03-01", label: "Vente au marché", total: "500", account: "707" });
  await page.getByRole("button", { name: "Valider" }).click();
  await expect(page.getByText("à valider")).toHaveCount(0);
  await tab(page, "Banque");
  const ofx = `<OFX><STMTTRN><DTPOSTED>20250302<TRNAMT>500.00<FITID>1<NAME>REMISE ESPECES</STMTTRN><STMTTRN><DTPOSTED>20250304<TRNAMT>-36.00<FITID>2<NAME>PRLV TELECOM MARS</STMTTRN><LEDGERBAL><BALAMT>464.00<DTASOF>20250331</LEDGERBAL></OFX>`;
  const file = { name: "releve.ofx", mimeType: "", buffer: Buffer.from(ofx) };
  await page.getByLabel("Importer un relevé").setInputFiles(file);
  await expect(page.getByText("2 opérations ajoutées.")).toBeVisible();
  await expect(page.getByText("C'est le solde annoncé par la banque au 31 mars 2025.")).toBeVisible();
  await page.getByRole("button", { name: "Rapprocher celle qui est certaine" }).click();
  await expect(page.getByText("1 opération rapprochée.")).toBeVisible();
  await page.getByRole("button", { name: "Enregistrer PRLV TELECOM MARS" }).click();
  await page.getByLabel(/^Nature/).fill("626");
  await page.getByRole("combobox", { name: "TVA" }).selectOption({ label: "20 %" });
  await expect(page.getByRole("table", { name: "Écriture correspondante" })).toContainText("6,00");
  await page.getByRole("button", { name: "Enregistrer et rapprocher" }).click();
  await expect(page.getByRole("heading", { name: "Tout le relevé est rapproché" })).toBeVisible();
  await expect(page.getByText("C'est le solde annoncé par la banque")).toBeVisible();
  await page.getByLabel("Importer un relevé").setInputFiles(file);
  await expect(page.getByText("0 opération ajoutée, 2 déjà connues.")).toBeVisible();
  await page.getByLabel("Importer un relevé").setInputFiles({ name: "photo.png", mimeType: "", buffer: Buffer.from("pas un relevé") });
  await expect(page.getByRole("alert")).toContainText("Colonnes introuvables");
});

test("lettrer, clôturer, exporter", async ({ page }) => {
  await join(page, "Zoé");
  await book(page, "Clôture");
  await openGuided(page);
  await guided(page, { income: true, day: "2025-10-01", label: "Mairie", total: "100", account: "706", payment: "411", piece: "FA-1" });
  await guided(page, { income: true, day: "2025-12-20", label: "École", total: "80", account: "706", payment: "411", piece: "FA-2" });
  await page.getByRole("button", { name: "Fermer" }).click();
  await page.getByRole("button", { name: "Saisir une écriture complète" }).click();
  await page.getByLabel("Date").fill("2025-11-02");
  await page.getByLabel("Libellé", { exact: true }).fill("Virement mairie");
  await page.getByLabel("Compte, ligne 1").fill("512");
  await page.getByLabel("Débit, ligne 1").fill("100");
  await page.getByLabel("Compte, ligne 2").fill("411");
  await page.getByLabel("Crédit, ligne 2").focus();
  await page.getByRole("button", { name: "Enregistrer le brouillon" }).click();
  await page.getByRole("button", { name: "Tout valider" }).click();
  await expect(page.getByText("à valider")).toHaveCount(0);

  await tab(page, "Comptes");
  await page.getByRole("link", { name: "411 Clients" }).click();
  await page.getByLabel("Mairie, débit").check();
  await expect(page.getByRole("button", { name: "Lettrer", exact: true })).toBeDisabled();
  await page.getByLabel("Virement mairie, crédit").check();
  await page.getByRole("button", { name: "Lettrer", exact: true }).click();
  await expect(page.getByRole("button", { name: "Délettrer A" })).toHaveCount(2);

  await tab(page, "Réglages");
  await page.getByLabel("SIREN").fill("732 829 320");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await tab(page, "Bilan et résultat");
  const download = page.waitForEvent("download");
  await page.getByRole("link", { name: "Télécharger le FEC" }).click();
  expect((await download).suggestedFilename()).toBe("732829320FEC20251231.txt");
  expect(readFileSync(await (await download).path(), "latin1").split("\r\n")).toHaveLength(8);
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: "Clôturer" }).click();
  await expect(page.getByRole("combobox", { name: "Exercice" }).locator("option:checked")).toHaveText("2025 (clos)");
  await tab(page, "Écritures");
  await expect(page.getByRole("button", { name: /^Saisir/ })).toHaveCount(0);
  await page.getByRole("combobox", { name: "Exercice" }).selectOption({ label: "2026" });
  const opening = page.getByRole("listitem").filter({ hasText: "À-nouveaux au 01/01/2026" });
  await expect(opening).toContainText("FA-2 École");
  await expect(opening).not.toContainText("FA-1");
});

test("partager en lecture seule", async ({ page, browser }: { page: Page; browser: Browser }) => {
  await join(page, "Lou");
  await book(page, "Association");
  await openGuided(page);
  await guided(page, { day: "2025-04-01", label: "Timbres", total: "12", account: "626" });
  const guest = await (await browser.newContext({ locale: "fr-FR" })).newPage();
  const email = await join(guest, "Bilal");
  await tab(page, "Réglages");
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByText(email)).toBeVisible();
  await guest.reload();
  await guest.getByRole("link", { name: "Association" }).click();
  await guest.getByRole("link", { name: "Timbres" }).click();
  await expect(guest.getByRole("heading", { name: "Timbres" })).toBeVisible();
  await expect(guest.getByRole("button", { name: /Valider|Modifier|Supprimer/ })).toHaveCount(0);
  await page.getByRole("button", { name: "Retirer Bilal" }).click();
  await expect(page.getByText(email)).toHaveCount(0);
  await guest.reload();
  await expect(guest.getByRole("alert")).toContainText("Introuvable");
});
