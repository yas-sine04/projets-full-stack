import { useCallback, useEffect, useState } from "react";
import { api, type PlanContent, type Summary } from "./api";
import { formatDate, kilometers, plural } from "./format";
import { ErrorText, useAction } from "./ui";

function today(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

const blank = (): PlanContent => ({
  name: "Nouvelle journée", date: today(), speedKmh: 30, depot: { lat: 48.8566, lon: 2.3522 },
  vehicles: [{ name: "Véhicule 1", capacity: 100, start: 480, end: 1080 }], stops: [],
});

export function Plans() {
  const [plans, setPlans] = useState<Summary[]>();
  const { busy, error, run } = useAction();
  const load = useCallback(() => run(async () => setPlans(await api.plans())), [run]);
  useEffect(() => void load(), [load]);

  const create = (content: () => Promise<PlanContent>) => run(async () => {
    const plan = await api.create(await content());
    location.hash = `#/journees/${plan.id}`;
  });
  const copy = (s: Summary) => create(async () => ({ ...(await api.plan(s.id)).content, name: `${s.name.slice(0, 72)} (copie)`, date: today() }));
  const remove = (s: Summary) => {
    if (!confirm(`Supprimer « ${s.name} » ? Cette action est définitive.`)) return;
    void run(async () => {
      await api.remove(s.id);
      setPlans(await api.plans());
    });
  };

  return (
    <main className="plans">
      <div className="head"><h1>Journées de livraison</h1><button className="primary" disabled={busy} onClick={() => void create(async () => blank())}>Nouvelle journée</button></div>
      <ErrorText error={error} />
      {plans?.length === 0 && <p>Aucune journée pour l'instant. Créez-en une, puis ajoutez vos livraisons à la main ou depuis un fichier CSV.</p>}
      <ul>
        {plans?.map((s) => (
          <li key={s.id}>
            <div>
              <a href={`#/journees/${s.id}`}>{s.name}</a>
              <span>{formatDate(s.date)}</span>
            </div>
            <span>{plural(s.stops, "livraison")}, {plural(s.vehicles, "véhicule")}</span>
            <span className={s.unassigned ? "warn" : undefined}>
              {s.meters === null ? "Pas encore calculée" : s.unassigned ? `${kilometers(s.meters)}, ${plural(s.unassigned, "non planifiée")}` : kilometers(s.meters)}
            </span>
            <div className="row-actions">
              <button disabled={busy} aria-label={`Copier ${s.name}`} onClick={() => void copy(s)}>Copier</button>
              <button disabled={busy} aria-label={`Supprimer ${s.name}`} onClick={() => remove(s)}>Supprimer</button>
            </div>
          </li>
        ))}
      </ul>
    </main>
  );
}
