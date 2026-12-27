import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { expect, type Page, test } from "@playwright/test";

const fresh = (word: string) => `${word} ${crypto.randomUUID().slice(0, 6)}`;

async function signIn(page: Page, path = "/") {
  await page.goto(path);
  await page.getByLabel("Mot de passe").fill("demo-pouls-2026");
  await page.getByRole("button", { name: "Entrer" }).click();
  await expect(page.getByRole("navigation", { name: "Principale" })).toBeVisible();
}

/** Un petit serveur du test, que Pouls ira voir. */
async function listen(handler: (req: IncomingMessage, res: ServerResponse) => void) {
  const server = createServer(handler);
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  return { url: `http://127.0.0.1:${(server.address() as AddressInfo).port}`, close: () => { server.closeAllConnections(); server.close(); } };
}

test("lire un tableau : valeurs, machine, période", async ({ page }) => {
  await page.goto("/");
  await page.getByLabel("Mot de passe").fill("pas le bon");
  await page.getByRole("button", { name: "Entrer" }).click();
  await expect(page.getByRole("alert")).toHaveText("Ce n'est pas le bon mot de passe.");
  await signIn(page);
  await expect(page.getByRole("heading", { name: "Boutique" })).toBeVisible();
  const traffic = page.getByRole("region", { name: "Trafic par page" }), cpu = page.getByRole("region", { name: "Processeur" });
  await expect(traffic.getByRole("button", { name: /^\/panier/ })).toBeVisible();
  await expect(cpu.getByRole("button", { name: /^web-/ })).toHaveCount(3);
  await cpu.getByRole("group").hover();
  await expect(cpu.getByRole("status")).toContainText("%");
  await expect(cpu.getByRole("status").getByRole("listitem")).toHaveCount(3);
  // Au clavier, on lit la même chose.
  await page.mouse.move(0, 0);
  await cpu.getByRole("group").focus();
  await page.keyboard.press("ArrowLeft");
  await expect(cpu.getByRole("status")).toContainText("web-2");
  await cpu.getByRole("button", { name: "Voir les valeurs" }).click();
  await expect(cpu.getByRole("columnheader", { name: "web-3" })).toBeVisible();
  expect(await cpu.getByRole("row").count()).toBeGreaterThan(50);
  await cpu.getByRole("button", { name: "Revenir au graphique" }).click();
  await page.getByRole("combobox", { name: "Machine" }).selectOption("web-1");
  await expect(cpu.getByRole("status")).toHaveCount(0);
  await expect(page.getByRole("region", { name: "Disque libre" }).getByRole("listitem")).toHaveCount(1);
  await page.getByLabel("Période").selectOption("1j");
  await expect(page).toHaveURL(/plage=1j/);
  // Glisser sur une courbe agrandit ce passage ; l'adresse suffit à le retrouver.
  const box = (await traffic.getByRole("group").boundingBox())!;
  await page.mouse.move(box.x + box.width * 0.4, box.y + 80);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width * 0.6, box.y + 90, { steps: 4 });
  await page.mouse.up();
  await expect(page.getByLabel("Période")).toHaveValue("fixe");
  await page.reload();
  await expect(page.getByLabel("Du", { exact: true })).toBeVisible();
  await expect(page.getByRole("combobox", { name: "Machine" })).toHaveValue("web-1");
});

test("composer un tableau", async ({ page, context }) => {
  const name = fresh("Essai");
  await signIn(page, "/tableaux");
  await page.getByLabel("Nouveau tableau").fill(name);
  await page.getByRole("button", { name: "Créer" }).click();
  await page.getByRole("button", { name: "Ajouter un graphique" }).click();
  const editor = page.getByRole("dialog", { name: "Graphique" });
  await editor.getByLabel("Titre").fill("Mémoire");
  await editor.getByLabel("Requête").fill("machine_memoire_octets{");
  await expect(editor.getByRole("alert")).toHaveText("La requête s'arrête trop tôt.");
  await editor.getByLabel("Requête").fill("machine_memoire_octets");
  await editor.getByLabel("Légende").fill("machine {instance}");
  await editor.getByLabel("Unité").selectOption("bytes");
  await expect(editor.getByRole("button", { name: /^machine web-1.*Go$/ })).toBeVisible();
  await editor.getByRole("button", { name: "Garder ce graphique" }).click();
  // La même page, ouverte ailleurs avant l'enregistrement, ne pourra pas l'écraser.
  const other = await context.newPage();
  await other.goto(page.url());
  await other.getByLabel("Nom du tableau").fill(`${name} bis`);
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("button", { name: "Modifier", exact: true })).toBeVisible();
  await expect(page.getByRole("region", { name: "Mémoire" }).getByRole("button", { name: /^machine web-3/ })).toBeVisible();
  await other.getByRole("button", { name: "Enregistrer" }).click();
  await expect(other.getByRole("alert")).toContainText("modifié ailleurs");
  await page.reload();
  await expect(page.getByRole("region", { name: "Mémoire" })).toBeVisible();
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: "Modifier", exact: true }).click();
  await page.getByRole("button", { name: "Supprimer le tableau" }).click();
  await expect(page.getByRole("heading", { name: "Tableaux" })).toBeVisible();
  await expect(page.getByRole("link", { name })).toHaveCount(0);
});

test("d'une requête à une alerte reçue", async ({ page }) => {
  const received: string[] = [], name = fresh("Trafic"), who = fresh("Astreinte");
  const hook = await listen((req, res) => { let b = ""; req.on("data", (c) => (b += c)).on("end", () => { received.push(b); res.writeHead(204).end(); }); });
  try {
    await signIn(page, "/explorer");
    await page.getByLabel("Chercher une mesure").fill("requêtes reçues");
    await page.getByRole("complementary").getByRole("button", { name: /http_requests_total/ }).click();
    await expect(page.getByLabel("Requête")).toHaveValue("rate(http_requests_total[$interval])");
    await expect(page.getByRole("region", { name: "Résultat" }).getByRole("button", { name: /route=\/panier/ }).first()).toBeVisible();
    await page.getByLabel("Requête").fill("sum by (instance) (http_requests_t");
    await page.getByLabel("Requête").press("Tab");
    await page.getByLabel("Requête").pressSequentially(") > 0");
    await page.getByLabel("Requête").press("Enter");
    await expect(page.getByText("Dernières valeurs (3)")).toBeVisible();
    await page.getByRole("link", { name: "Alertes", exact: true }).click();
    await page.getByLabel("Nom").fill(who);
    await page.getByLabel("Adresse", { exact: true }).fill(hook.url);
    await page.getByRole("button", { name: "Ajouter", exact: true }).click();
    await page.getByRole("button", { name: `Essayer ${who}` }).click();
    await expect(page.getByText("Message d'essai arrivé.")).toBeVisible();
    await page.goBack();
    await page.getByRole("link", { name: "En faire une alerte" }).click();
    const editor = page.getByRole("dialog", { name: "Règle d'alerte" });
    await expect(editor.getByText("En ce moment, 3 séries")).toBeVisible();
    await editor.getByLabel("Nom").fill(name);
    await editor.getByLabel("Prévenir si cela dure").selectOption("0");
    await editor.getByLabel("Message").fill(`${name} sur {instance}`);
    await editor.getByRole("button", { name: "Enregistrer la règle" }).click();
    await expect(page.getByText(`${name} sur web-2`)).toBeVisible({ timeout: 25_000 });
    await expect(page.getByRole("banner").getByRole("link", { name: /alertes? en cours/ })).toBeVisible();
    await expect.poll(() => received.some((b) => b.includes(`${name} sur web-3`) && JSON.parse(b).status === "firing")).toBe(true);
    page.on("dialog", (d) => d.accept());
    await page.getByLabel(`Sourdine pour ${name}`).selectOption("8");
    await expect(page.getByRole("listitem").filter({ hasText: name }).getByRole("button", { name: "Remettre le son" })).toBeVisible();
    await page.getByRole("button", { name: `Modifier ${name}` }).click();
    await editor.getByRole("button", { name: "Supprimer" }).click();
    await expect(page.getByRole("button", { name: `Modifier ${name}` })).toHaveCount(0);
    await page.getByRole("button", { name: `Retirer ${who}` }).click();
    await expect(page.getByRole("button", { name: `Retirer ${who}` })).toHaveCount(0);
  } finally {
    hook.close();
  }
});

test("relever une source, puis la voir tomber", async ({ page }) => {
  const job = fresh("sonde");
  const source = await listen((_, res) => res.end("# HELP bac_litres Niveau du bac\n# TYPE bac_litres gauge\nbac_litres 42\n"));
  try {
    await signIn(page, "/sources");
    await page.getByLabel("Nom").fill(job);
    await page.getByLabel("Adresse", { exact: true }).fill(`${source.url}/metrics`);
    await page.getByLabel("Relever toutes les").selectOption("5");
    await page.getByLabel("Étiquettes à ajouter").fill("lieu=cave");
    await page.getByRole("button", { name: "Ajouter" }).click();
    const row = page.getByRole("listitem").filter({ hasText: job });
    await expect(row).toContainText("Répond", { timeout: 15_000 });
    await expect(row).toContainText("1 mesure");
    source.close();
    await expect(row).toContainText("Connexion refusée", { timeout: 20_000 });
    page.on("dialog", (d) => d.accept());
    await page.getByRole("button", { name: `Retirer ${job}` }).click();
    await expect(row).toHaveCount(0);
    await page.goto(`/explorer?requete=${encodeURIComponent(`max_over_time(bac_litres{job="${job}",lieu="cave"}[10m])`)}`);
    await expect(page.getByText("Dernières valeurs (1)")).toBeVisible();
  } finally {
    source.close();
  }
});

test("envoyer et relire des mesures avec des jetons", async ({ page, request }) => {
  await signIn(page, "/reglages");
  const make = async (name: string, kind: string) => {
    await page.getByLabel("Nom").fill(name);
    await page.getByLabel("Permet de").selectOption(kind);
    await page.getByRole("button", { name: "Créer un jeton" }).click();
    const token = await page.getByLabel("Jeton", { exact: true }).inputValue();
    await page.getByRole("button", { name: "C'est noté" }).click();
    return { authorization: `Bearer ${token}` };
  };
  const writer = fresh("envoi"), metric = `essai_${crypto.randomUUID().slice(0, 6)}`;
  const write = await make(writer, "write"), read = await make(fresh("lecture"), "read");
  const send = () => request.post("/api/v1/import?job=essai", { headers: write, data: `${metric} 7\n` });
  expect((await send()).status()).toBe(204);
  const answer = await (await request.get(`/api/v1/query?query=${metric}`, { headers: read })).json();
  expect(answer.data.result[0].value[1]).toBe("7");
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: `Supprimer ${writer}` }).click();
  await expect(page.getByRole("button", { name: `Supprimer ${writer}` })).toHaveCount(0);
  expect((await send()).status()).toBe(401);
});
