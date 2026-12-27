import { type FormEvent, type ReactNode, useEffect, useRef, useState } from "react";
import { messageOf } from "./api";

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog ref={ref} aria-labelledby="modal-title" onCancel={(e) => { e.preventDefault(); onClose(); }}>
      <h2 id="modal-title">{title}</h2>
      {children}
    </dialog>
  );
}

export function useSubmit() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  async function submit(action: () => Promise<unknown>): Promise<boolean> {
    setBusy(true);
    setError("");
    try {
      await action();
      return true;
    } catch (e) {
      setError(messageOf(e));
      return false;
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, submit };
}

/** Champ unique avec bouton, pour créer une carte, une colonne ou un tableau. */
export function QuickAdd({ label, action, maxLength, onAdd }: { label: string; action: string; maxLength: number; onAdd: (text: string) => Promise<unknown> }) {
  const [text, setText] = useState("");
  const { busy, error, submit } = useSubmit();
  async function add(e: FormEvent) {
    e.preventDefault();
    if (text.trim() && (await submit(() => onAdd(text)))) setText("");
  }
  return (
    <form className="quick" onSubmit={add}>
      <input aria-label={label} placeholder={label} maxLength={maxLength} value={text} onChange={(e) => setText(e.target.value)} readOnly={busy} />
      {text.trim() && <button className="primary" disabled={busy}>{action}</button>}
      {error && <p role="alert" className="error">{error}</p>}
    </form>
  );
}

export function initials(name: string): string {
  const words = name.trim().split(/\s+/);
  return ((words[0]?.[0] ?? "") + (words.length > 1 ? words.at(-1)![0] : "")).toUpperCase();
}
export function Avatar({ name }: { name: string }) {
  return <span className="avatar" role="img" title={name} aria-label={name}>{initials(name)}</span>;
}

export const formatDay = (day: string) =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString("fr-FR", { day: "numeric", month: "short", timeZone: "UTC" });
export const today = () => new Date().toLocaleDateString("sv-SE");
