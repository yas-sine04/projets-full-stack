import { useCallback, useEffect, useRef, useState } from "react";
import { api, ApiError, follow, type Place, type Plan, type PlanContent, type Progress } from "./api";
import { routeSheet } from "./csv";
import { Editor, type Placing } from "./Editor";
import { formatNumber, kilometers, plural } from "./format";
import { MapView } from "./MapView";
import { Timeline } from "./Timeline";
import { ErrorText, useAction, useLeaveGuard } from "./ui";

const sameProblem = (a: PlanContent, b: PlanContent) => JSON.stringify({ ...a, name: "", date: "" }) === JSON.stringify({ ...b, name: "", date: "" });

export function PlanPage({ id }: { id: number }) {
  const [plan, setPlan] = useState<Plan>();
  const [content, setContent] = useState<PlanContent>();
  const [progress, setProgress] = useState<Progress>();
  const [outcome, setOutcome] = useState("");
  const [seconds, setSeconds] = useState(10);
  const [selected, setSelected] = useState<number | null>(null);
  const [focus, setFocus] = useState<number | null>(null);
  const [placing, setPlacing] = useState<Placing>(null);
  const { busy, error, run } = useAction();
  const unfollow = useRef(() => {});

  const load = useCallback(async () => {
    const fresh = await api.plan(id);
    setPlan(fresh);
    setContent(fresh.content);
  }, [id]);

  const draft = useRef({ plan, content });
  draft.current = { plan, content };
  /** Relit la journée sans jamais toucher à une saisie en cours. */
  const refresh = useCallback(async () => {
    const fresh = await api.plan(id);
    const now = draft.current;
    if (now.plan?.version === fresh.version) {
      setPlan(fresh); // seules les tournées ont pu changer : le contenu affiché est laissé tel quel
      return;
    }
    // Modifiée ailleurs : on l'adopte, sauf saisie en cours. Le conflit sera alors signalé à l'enregistrement.
    if (now.plan && JSON.stringify(now.plan.content) !== JSON.stringify(now.content)) return;
    setPlan(fresh);
    setContent(fresh.content);
  }, [id]);

  const watch = useCallback(() => {
    unfollow.current();
    unfollow.current = follow(id, (p) => {
      if (p.state === "WAITING" || p.state === "RUNNING") {
        setProgress(p);
        return;
      }
      setProgress(undefined);
      if (p.state === "DONE") {
        setPlan((current) => current && { ...current, solution: p.solution });
        setOutcome(`Calcul terminé : ${formatNumber(p.iterations)} variantes essayées.`);
      } else if (p.state === "FAILED") setOutcome("Le calcul a échoué. Réessayez.");
      else void run(refresh); // terminé pendant une coupure, ou données modifiées ailleurs
    }, () => {
      setProgress(undefined);
      void run(refresh);
    });
  }, [id, refresh, run]);

  useEffect(() => {
    void run(async () => {
      await load();
      watch(); // retrouve un calcul lancé avant un rechargement ou dans un autre onglet
    });
    return () => unfollow.current();
  }, [load, watch, run]);

  const dirty = plan !== undefined && content !== undefined && JSON.stringify(plan.content) !== JSON.stringify(content);
  useLeaveGuard(dirty);

  if (!plan || !content) return <main className="plans"><p><a href="#/">Toutes les journées</a></p><ErrorText error={error} /></main>;

  const running = progress !== undefined;
  const solution = running ? (progress.solution ?? null) : sameProblem(plan.content, content) ? plan.solution : null;
  const save = async () => {
    if (!dirty) return;
    const saved = await api.save(id, plan.version, content);
    setPlan(saved);
    setContent(saved.content);
  };
  const optimise = () => run(async () => {
    setOutcome("");
    setPlacing(null);
    await save();
    await api.optimise(id, seconds);
    watch();
  });
  const change = (next: PlanContent) => {
    setOutcome("");
    setContent(next);
  };
  const place = (at: Place) => {
    if (placing === "depot") change({ ...content, depot: at });
    else if (selected !== null) change({ ...content, stops: content.stops.map((s, i) => (i === selected ? { ...s, at } : s)) });
    setPlacing(null);
  };
  const download = () => {
    if (!solution) return;
    const url = URL.createObjectURL(new Blob([routeSheet(content, solution)], { type: "text/csv;charset=utf-8" }));
    const link = Object.assign(document.createElement("a"), { href: url, download: `tournees-${content.date}.csv` });
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  const conflict = error instanceof ApiError && error.code === "VERSION_CONFLICT";
  const elapsed = progress ? Math.min(1, progress.elapsedMillis / progress.limitMillis) : 0;

  return (
    <main className="plan">
      <div className="side">
        <p><a href="#/">Toutes les journées</a></p>
        <label className="sr-label">Nom de la journée<input className="title" value={content.name} maxLength={80} required disabled={running} onChange={(e) => change({ ...content, name: e.target.value })} /></label>
        <label>Date<input type="date" value={content.date} required disabled={running} onChange={(e) => e.target.value && change({ ...content, date: e.target.value })} /></label>
        <div className="compute">
          {running ? (
            <>
              <p>{progress.state === "WAITING" ? "En attente d'un calculateur libre…" : "Recherche de meilleures tournées…"}</p>
              <Clock key={progress.state} startAt={elapsed} seconds={progress.limitMillis / 1000} running={progress.state === "RUNNING"} />
              <button onClick={() => void run(() => api.stop(id))} disabled={busy}>Arrêter et garder le meilleur résultat</button>
            </>
          ) : (
            <>
              <label>Temps de calcul
                <select value={seconds} onChange={(e) => setSeconds(Number(e.target.value))}>
                  <option value={3}>3 secondes</option><option value={10}>10 secondes</option><option value={30}>30 secondes</option><option value={120}>2 minutes</option>
                </select>
              </label>
              <button className="primary" disabled={busy || content.stops.length === 0 || content.vehicles.length === 0} onClick={() => void optimise()}>Calculer les tournées</button>
              <button disabled={busy || !dirty} onClick={() => void run(save)}>{dirty ? "Enregistrer" : "Enregistré"}</button>
            </>
          )}
          <ErrorText error={error} />
          {conflict && <button onClick={() => void run(load)}>Recharger la version enregistrée</button>}
        </div>
        <Editor content={content} solution={solution} disabled={running} onChange={change} selected={selected} onSelect={setSelected} placing={placing} onPlacing={setPlacing} />
      </div>
      <div className="result">
        <MapView content={content} solution={solution} selected={selected} onSelect={setSelected} focus={focus} onPlace={placing && !running ? place : null} />
        <div className="figures">
          {solution ? (
            <>
              <p><strong>{kilometers(solution.meters)}</strong> au total</p>
              <p><strong>{content.stops.length - solution.unassigned.length}</strong> sur {plural(content.stops.length, "livraison")}</p>
              {solution.unassigned.length > 0 && <p className="warn">{plural(solution.unassigned.length, "non planifiée")}</p>}
              {!running && <button onClick={download}>Télécharger la feuille de route</button>}
            </>
          ) : <p>{content.stops.length === 0 ? "Ajoutez des livraisons pour commencer." : "Lancez le calcul pour obtenir les tournées."}</p>}
          <p role="status">{outcome}</p>
        </div>
        {solution && <Timeline content={content} solution={solution} focus={focus} onFocus={setFocus} selected={selected} onSelect={setSelected} />}
      </div>
    </main>
  );
}

/** Le serveur ne parle que lorsqu'il progresse : entre-temps, la barre avance toute seule. */
function Clock({ startAt, seconds, running }: { startAt: number; seconds: number; running: boolean }) {
  const [begin] = useState(() => Date.now() - startAt * seconds * 1000);
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 250);
    return () => clearInterval(timer);
  }, []);
  return <progress aria-label="Avancement du calcul" max={1} value={running ? Math.min(1, Math.max(0, now - begin) / (seconds * 1000)) : 0} />;
}
