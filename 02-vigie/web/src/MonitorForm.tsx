import { type FormEvent, useState } from "react";
import { api, ApiError, messageOf, type Monitor, type Settings } from "./api";
import { Modal } from "./parts";

const INTERVALS = [[30, "30 secondes"], [60, "1 minute"], [300, "5 minutes"], [900, "15 minutes"], [3600, "1 heure"], [86400, "1 jour"]] as const;
const DEFAULTS: Settings = {
  name: "", url: "https://", intervalS: 60, timeoutMs: 10000, expectedStatus: 0, keyword: "", failureThreshold: 2, paused: false, public: false,
};

export function MonitorForm({ monitor, onClose, onSaved }: { monitor?: Monitor; onClose: () => void; onSaved: (m: Monitor) => void }) {
  const [form, setForm] = useState<Settings>(() => {
    if (!monitor) return DEFAULTS;
    // Seuls les réglages sont renvoyés : le serveur refuse les champs qu'il ne connaît pas.
    const { name, url, intervalS, timeoutMs, expectedStatus, keyword, failureThreshold, paused, public: visible } = monitor;
    return { name, url, intervalS, timeoutMs, expectedStatus, keyword, failureThreshold, paused, public: visible };
  });
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const set = (patch: Partial<Settings>) => setForm({ ...form, ...patch });
  const intervals = INTERVALS.some(([s]) => s === form.intervalS) ? INTERVALS : [...INTERVALS, [form.intervalS, `${form.intervalS} secondes`] as const];
  const invalid = (field: keyof Settings) => (error instanceof ApiError && error.field === field ? { "aria-invalid": true, "aria-describedby": "form-error" } : {});

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    try {
      onSaved(await api.save(monitor?.id, form));
    } catch (err) {
      setError(err);
      setBusy(false);
    }
  }

  return (
    <Modal title={monitor ? "Modifier la sonde" : "Ajouter une sonde"} onClose={onClose}>
      <form onSubmit={submit} noValidate>
        <label>Nom<input autoFocus value={form.name} onChange={(e) => set({ name: e.target.value })} {...invalid("name")} /></label>
        <label>Adresse<input type="url" value={form.url} onChange={(e) => set({ url: e.target.value })} {...invalid("url")} /></label>
        <div className="row">
          <label>Vérifier toutes les
            <select value={form.intervalS} onChange={(e) => set({ intervalS: Number(e.target.value) })}>
              {intervals.map(([s, label]) => <option key={s} value={s}>{label}</option>)}
            </select>
          </label>
          <label>Alerter après
            <select value={form.failureThreshold} onChange={(e) => set({ failureThreshold: Number(e.target.value) })}>
              {Array.from({ length: 10 }, (_, i) => i + 1).map((n) => <option key={n} value={n}>{n} échec{n > 1 ? "s" : ""}</option>)}
            </select>
          </label>
        </div>
        <div className="row">
          <label>Délai maximal (ms)<input type="number" value={form.timeoutMs || ""} onChange={(e) => set({ timeoutMs: Math.trunc(Number(e.target.value)) })} {...invalid("timeoutMs")} /></label>
          <label>Code HTTP attendu<input type="number" placeholder="Tout code 2xx" value={form.expectedStatus || ""} onChange={(e) => set({ expectedStatus: Math.trunc(Number(e.target.value)) })} {...invalid("expectedStatus")} /></label>
        </div>
        <label>Texte attendu dans la page (facultatif)<input value={form.keyword} onChange={(e) => set({ keyword: e.target.value })} {...invalid("keyword")} /></label>
        <label className="check"><input type="checkbox" checked={form.public} onChange={(e) => set({ public: e.target.checked })} />Afficher sur la page d'état publique</label>
        <label className="check"><input type="checkbox" checked={form.paused} onChange={(e) => set({ paused: e.target.checked })} />Mettre en pause</label>
        {error !== undefined && <p id="form-error" role="alert" className="error">{messageOf(error)}</p>}
        <div className="actions">
          <button type="button" onClick={onClose}>Fermer</button>
          <button className="primary" disabled={busy}>Enregistrer</button>
        </div>
      </form>
    </Modal>
  );
}
