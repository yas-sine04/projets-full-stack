import { type MouseEvent, type ReactNode, useEffect, useRef, useState } from "react";
import type { Check, State } from "./api";

export function Badge({ state, paused }: { state: State; paused?: boolean }) {
  const kind = paused ? "paused" : state;
  const label = { up: "En ligne", down: "En panne", pending: "En attente", paused: "En pause" }[kind];
  const shape = { up: "M4 8.5l3 3 5-6", down: "M5 5l6 6M11 5l-6 6", pending: "M8 4.5V8l2.5 1.5", paused: "M6 5v6M10 5v6" }[kind];
  return (
    <span className={`badge ${kind}`}>
      <svg width="18" height="18" viewBox="0 0 16 16" aria-hidden="true"><circle cx="8" cy="8" r="8" /><path d={shape} /></svg>
      {label}
    </span>
  );
}

/** Dernières vérifications : la hauteur donne la latence, une barre pleine et rouge un échec. */
export function Recent({ checks }: { checks: Check[] }) {
  const slowest = Math.max(1, ...checks.filter((c) => c.ok).map((c) => c.latencyMs));
  const failed = checks.filter((c) => !c.ok).length;
  return (
    <svg className="recent" viewBox="0 0 160 28" role="img" aria-label={`${checks.length} dernières vérifications, ${failed} en échec`}>
      {checks.map((c, i) => {
        const height = c.ok ? Math.max(3, (c.latencyMs / slowest) * 24) : 28;
        return <rect key={i} className={c.ok ? "" : "fail"} x={(40 - checks.length + i) * 4} y={28 - height} width={2.5} height={height} rx={1} />;
      })}
    </svg>
  );
}

export function navigate(path: string) {
  history.pushState(null, "", path);
  dispatchEvent(new PopStateEvent("popstate"));
  scrollTo(0, 0);
}
export function usePath(): string {
  const [path, setPath] = useState(location.pathname);
  useEffect(() => {
    const update = () => setPath(location.pathname);
    addEventListener("popstate", update);
    return () => removeEventListener("popstate", update);
  }, []);
  return path;
}
export function Link({ to, children, ...rest }: { to: string; children: ReactNode; className?: string }) {
  function click(e: MouseEvent) {
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    navigate(to);
  }
  return <a href={to} onClick={click} {...rest}>{children}</a>;
}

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
