import { useEffect } from "react";
import { date, size } from "./format";
import { call, ErrorText, Loaded, plural, useAction, useData, useTitle } from "./lib";
import type { Cluster, DiskInfo } from "./types";

const STATES: Record<DiskInfo["state"], string> = { ONLINE: "En service", FILLING: "Se remplit", FAILED: "Hors service", BLANK: "Vide" };

export function DisksPage() {
  const cluster = useData<Cluster>("/cluster");
  const { busy, error, run } = useAction();
  useTitle("Disques");
  useEffect(() => { const t = setInterval(() => void cluster.reload(), 2000); return () => clearInterval(t); }, [cluster.reload]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <>
      <h1>Disques</h1>
      <Loaded from={cluster}>{(c) => {
        const sound = c.disks.filter((d) => d.state === "ONLINE").length, bad = c.disks.length - sound, left = c.parity - bad;
        return (
          <>
            <p className={left < 0 || !c.writable ? "state bad" : bad ? "state warn" : "state"} role="status">{c.lost.length > 0 ? "Des objets sont perdus. Remettez les disques d'origine si vous les avez encore."
              : !c.writable ? "Trop de disques manquent : les écritures sont suspendues, et des objets peuvent être illisibles."
              : bad === 0 ? `Tout va bien. ${plural(c.parity, "disque")} ${c.parity > 1 ? "peuvent" : "peut"} tomber en panne sans rien perdre.`
              : left > 0 ? `Rien n'est perdu. ${plural(left, "disque")} de plus ${left > 1 ? "peuvent" : "peut"} encore tomber en panne.`
              : left === 0 ? "Rien n'est perdu, mais plus aucun autre disque ne doit tomber en panne." : "Plus de disques sont touchés que ce que l'ensemble supporte."}</p>
            <ul className="silos">{c.disks.map((d) => { const used = d.total ? 1 - d.free! / d.total : 0; return (
              <li key={d.slot}><div className={`silo ${d.state.toLowerCase()}`} aria-hidden="true"><span style={{ height: `${Math.max(used * 100, d.total ? 2 : 0)}%` }} /></div>
                <div className="about"><h2>Disque {d.slot + 1}</h2><p className={d.state === "ONLINE" ? "strong" : "strong error"}>{STATES[d.state]}</p>
                  {d.total ? <p>{size(d.free!)} libres sur {size(d.total)}</p> : d.state !== "BLANK" && <p>{d.reason}</p>}<p className="muted code">{d.path}</p>
                  {d.repaired > 0 && <p className="muted">{plural(d.repaired, "morceau réparé", "morceaux réparés")}{d.corrupted > 0 && `, dont ${d.corrupted.toLocaleString("fr-FR")} abîmés`}</p>}
                  {d.state === "BLANK" && <button className="primary" disabled={busy} onClick={() => { if (confirm(`Utiliser le disque vide ${d.path} ? S'il devait contenir des données, vérifiez d'abord qu'il est bien monté.`)) void run(async () => { await call("POST", `/disks/${d.slot}`, {}); await cluster.reload(); }); }}>Utiliser ce disque</button>}</div></li>); })}</ul>
            <ErrorText error={error} />
            <section><h2>Vérification</h2>
              {c.pass ? <><p>{c.pass.deep ? "Relecture de tous les contenus" : "Recherche des morceaux manquants"} : {c.pass.done.toLocaleString("fr-FR")} sur {c.pass.total.toLocaleString("fr-FR")}, {plural(c.pass.repaired, "réparé")}.</p><progress max={c.pass.total || 1} value={c.pass.done} aria-label="Vérification" /></>
                : <><p>{c.lastCheck ? `Dernière relecture complète : ${date(c.lastCheck)}.` : "Aucune relecture complète pour l'instant."} Elle a lieu chaque semaine et répare ce qui s'est abîmé.</p><div><button disabled={busy} onClick={() => void run(async () => { await call("POST", "/check", {}); await cluster.reload(); })}>Tout relire maintenant</button></div></>}
              {c.lost.length > 0 && <><h3>Objets perdus</h3><ul>{c.lost.map((o) => <li key={o} className="code">{o}</li>)}</ul></>}</section>
            <section><h2>Répartition</h2><p>Chaque contenu est coupé en {c.data} morceaux, plus {c.parity} de secours, un par disque. {c.data} morceaux suffisent à le retrouver. {plural(c.contents, "contenu")} {c.contents > 1 ? "sont gardés" : "est gardé"}.</p></section>
          </>
        );
      }}</Loaded>
    </>
  );
}
