import { type ReactNode, useEffect, useState } from "react";
import type { Place, PlanContent, Solution, Stop, Vehicle } from "./api";
import { parseStops } from "./csv";
import { fromTime, letter, plural, secondsToTime, toTime } from "./format";

const MAX_VEHICLES = 8;
const MAX_STOPS = 300;

/** Champ numérique : garde le texte en cours de frappe et ne transmet que des nombres acceptables. */
function NumberInput({ value, min, max, step = 1, onChange }: { value: number; min: number; max: number; step?: number | "any"; onChange: (value: number) => void }) {
  const [text, setText] = useState(String(value));
  useEffect(() => setText((t) => (t !== "" && Number(t) === value ? t : String(value))), [value]);
  return (
    <input type="number" required min={min} max={max} step={step} value={text}
      onChange={(e) => {
        setText(e.target.value);
        if (e.target.validity.valid) onChange(Number(e.target.value));
      }}
      onBlur={() => setText(String(value))} />
  );
}

const TimeInput = ({ value, onChange }: { value: number; onChange: (value: number) => void }) => (
  <input type="time" required value={toTime(value)} onChange={(e) => {
    const minutes = fromTime(e.target.value);
    if (minutes !== null) onChange(minutes);
  }} />
);

function PlaceFields({ place, onChange }: { place: Place; onChange: (place: Place) => void }) {
  return (
    <div className="pair">
      <label>Latitude<NumberInput value={place.lat} min={-85} max={85} step="any" onChange={(lat) => onChange({ ...place, lat })} /></label>
      <label>Longitude<NumberInput value={place.lon} min={-180} max={180} step="any" onChange={(lon) => onChange({ ...place, lon })} /></label>
    </div>
  );
}

export type Placing = "depot" | "stop" | null;
interface EditorProps {
  content: PlanContent; solution: Solution | null; disabled: boolean;
  onChange: (content: PlanContent) => void;
  selected: number | null; onSelect: (stop: number | null) => void;
  placing: Placing; onPlacing: (placing: Placing) => void;
}

function StopForm({ stop, number, placing, onPlacing, onChange, onRemove, onClose, status }: {
  stop: Stop; number: number; placing: boolean; onPlacing: () => void; onChange: (stop: Stop) => void; onRemove: () => void; onClose: () => void; status: ReactNode;
}) {
  return (
    <div className="card" role="group" aria-label={`Livraison ${number}`}>
      <label>Nom de la livraison<input value={stop.name} maxLength={80} required onChange={(e) => onChange({ ...stop, name: e.target.value })} /></label>
      {status}
      <PlaceFields place={stop.at} onChange={(at) => onChange({ ...stop, at })} />
      <button aria-pressed={placing} onClick={onPlacing}>Placer sur la carte</button>
      <div className="pair">
        <label>Quantité<NumberInput value={stop.demand} min={0} max={100_000} onChange={(demand) => onChange({ ...stop, demand })} /></label>
        <label>Durée sur place (min)<NumberInput value={stop.service} min={0} max={480} onChange={(service) => onChange({ ...stop, service })} /></label>
        <label>Ouverture<TimeInput value={stop.open} onChange={(open) => onChange({ ...stop, open })} /></label>
        <label>Fermeture<TimeInput value={stop.close} onChange={(close) => onChange({ ...stop, close })} /></label>
      </div>
      {stop.open > stop.close && <p className="error">La fermeture doit suivre l'ouverture.</p>}
      <div className="split"><button className="danger" onClick={onRemove}>Supprimer la livraison</button><button onClick={onClose}>Terminé</button></div>
    </div>
  );
}

const REASONS = {
  TOO_LARGE: "Quantité supérieure à la capacité de tous les véhicules.",
  UNREACHABLE: "Aucun véhicule ne peut y être à l'heure, même sans autre livraison.",
  NO_ROOM: "Plus de place ou de temps dans les tournées.",
};

export function Editor({ content, solution, disabled, onChange, selected, onSelect, placing, onPlacing }: EditorProps) {
  const [tab, setTab] = useState<"stops" | "vehicles">("stops");
  const [importErrors, setImportErrors] = useState<string[]>([]);
  const { stops, vehicles } = content;
  useEffect(() => {
    if (selected !== null) setTab("stops");
  }, [selected]);

  const setStop = (index: number, stop: Stop) => onChange({ ...content, stops: stops.map((s, i) => (i === index ? stop : s)) });
  const setVehicle = (index: number, vehicle: Vehicle) => onChange({ ...content, vehicles: vehicles.map((v, i) => (i === index ? vehicle : v)) });
  const visits = new Map(solution?.routes.flatMap((r) => r.visits.map((v, i) => [v.stop, { text: `${letter(r.vehicle)}${i + 1}`, vehicle: r.vehicle, begin: v.begin }] as const)));
  const reasons = new Map(solution?.unassigned.map((u) => [u.stop, REASONS[u.reason]]));

  function addStop() {
    onChange({ ...content, stops: [...stops, { name: `Livraison ${stops.length + 1}`, at: content.depot, demand: 1, service: 5, open: 480, close: 1080 }] });
    onSelect(stops.length);
    onPlacing("stop");
  }
  async function importFile(file: File) {
    const { stops: added, errors } = parseStops(await file.text());
    if (stops.length + added.length > MAX_STOPS) errors.push(`Le total dépasserait ${MAX_STOPS} livraisons.`);
    setImportErrors(errors);
    if (errors.length === 0) onChange({ ...content, stops: [...stops, ...added] });
  }

  const current = selected === null ? undefined : stops[selected];
  return (
    <fieldset className="editor" disabled={disabled}>
      <legend className="sr">Données de la journée</legend>
      <div className="tabs">
        <button aria-pressed={tab === "stops"} onClick={() => setTab("stops")}>Livraisons ({stops.length})</button>
        <button aria-pressed={tab === "vehicles"} onClick={() => setTab("vehicles")}>Véhicules et dépôt</button>
      </div>
      {tab === "stops" && (
        <>
          <div className="split">
            <button onClick={addStop} disabled={stops.length >= MAX_STOPS}>Ajouter une livraison</button>
            <label className="file">Importer un CSV<input type="file" accept=".csv,text/csv" onChange={(e) => {
              const file = e.target.files?.[0];
              e.target.value = ""; // permet de reprendre le même fichier corrigé
              if (file) void importFile(file);
            }} /></label>
          </div>
          {importErrors.length > 0 && (
            <div role="alert" className="error">
              <p>Rien n'a été importé.</p>
              <ul>{importErrors.slice(0, 8).map((e, i) => <li key={i}>{e}</li>)}</ul>
              {importErrors.length > 8 && <p>Et {plural(importErrors.length - 8, "autre erreur", "autres erreurs")}.</p>}
            </div>
          )}
          {stops.length === 0 && <p className="hint">Colonnes du CSV : nom, latitude, longitude, puis au choix quantité, durée, ouverture, fermeture.</p>}
          {selected !== null && current && (
            <StopForm key={selected} stop={current} number={selected + 1} placing={placing === "stop"} onPlacing={() => onPlacing(placing === "stop" ? null : "stop")}
              status={reasons.has(selected) ? <p className="warn">Non planifiée : {reasons.get(selected)}</p> : visits.has(selected) ? <p>Étape {visits.get(selected)!.text}, à {secondsToTime(visits.get(selected)!.begin)}.</p> : null}
              onChange={(s) => setStop(selected, s)}
              onRemove={() => { onSelect(null); onPlacing(null); onChange({ ...content, stops: stops.filter((_, i) => i !== selected) }); }}
              onClose={() => { onSelect(null); onPlacing(null); }} />
          )}
          <ul className="stops">
            {stops.map((s, i) => {
              const visit = visits.get(i);
              return (
                <li key={i}>
                  <button aria-pressed={selected === i} onClick={() => { onSelect(i); onPlacing(null); }}>
                    <span>{s.name}<small>{toTime(s.open)} à {toTime(s.close)}, quantité {s.demand}</small></span>
                    {visit ? <b style={{ borderColor: `var(--v${visit.vehicle})` }}>{visit.text}</b> : reasons.has(i) && <b className="warn">Non planifiée</b>}
                  </button>
                </li>
              );
            })}
          </ul>
        </>
      )}
      {tab === "vehicles" && (
        <>
          <div className="card" role="group" aria-label="Dépôt">
            <h2>Dépôt</h2>
            <PlaceFields place={content.depot} onChange={(depot) => onChange({ ...content, depot })} />
            <button aria-pressed={placing === "depot"} onClick={() => onPlacing(placing === "depot" ? null : "depot")}>Placer sur la carte</button>
            <label>Vitesse moyenne (km/h)<NumberInput value={content.speedKmh} min={5} max={130} onChange={(speedKmh) => onChange({ ...content, speedKmh })} /></label>
          </div>
          {vehicles.map((v, i) => (
            <div className="card" key={i} role="group" aria-label={`Véhicule ${letter(i)}`} style={{ borderLeft: `5px solid var(--v${i})` }}>
              <label>Nom du véhicule {letter(i)}<input value={v.name} maxLength={40} required onChange={(e) => setVehicle(i, { ...v, name: e.target.value })} /></label>
              <label>Capacité<NumberInput value={v.capacity} min={1} max={100_000} onChange={(capacity) => setVehicle(i, { ...v, capacity })} /></label>
              <div className="pair">
                <label>Départ après<TimeInput value={v.start} onChange={(start) => setVehicle(i, { ...v, start })} /></label>
                <label>Retour avant<TimeInput value={v.end} onChange={(end) => setVehicle(i, { ...v, end })} /></label>
              </div>
              {v.start >= v.end && <p className="error">Le retour doit suivre le départ.</p>}
              <button className="danger" onClick={() => onChange({ ...content, vehicles: vehicles.filter((_, j) => j !== i) })}>Retirer {v.name || "ce véhicule"}</button>
            </div>
          ))}
          <button disabled={vehicles.length >= MAX_VEHICLES} onClick={() => onChange({ ...content, vehicles: [...vehicles, { name: `Véhicule ${vehicles.length + 1}`, capacity: 100, start: 480, end: 1080 }] })}>Ajouter un véhicule</button>
        </>
      )}
    </fieldset>
  );
}
