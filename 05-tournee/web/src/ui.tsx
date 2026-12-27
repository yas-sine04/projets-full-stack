import { useCallback, useEffect, useRef, useState } from "react";

export const messageOf = (error: unknown) => (error instanceof Error ? error.message : "Une erreur est survenue.");

let guard: (() => boolean) | undefined;
/** Demande confirmation avant de quitter une page aux changements non enregistrés. */
export function useLeaveGuard(active: boolean) {
  useEffect(() => {
    if (!active) return;
    guard = () => confirm("Quitter sans enregistrer vos changements ?");
    const beforeUnload = (e: BeforeUnloadEvent) => e.preventDefault();
    addEventListener("beforeunload", beforeUnload);
    return () => {
      guard = undefined;
      removeEventListener("beforeunload", beforeUnload);
    };
  }, [active]);
}

export function useHash(): string {
  const [hash, setHash] = useState(location.hash);
  const current = useRef(hash);
  useEffect(() => {
    const update = () => {
      if (location.hash === current.current) return;
      if (guard && !guard()) {
        history.pushState(null, "", current.current || "#/");
        return;
      }
      current.current = location.hash;
      setHash(location.hash);
    };
    addEventListener("hashchange", update);
    return () => removeEventListener("hashchange", update);
  }, []);
  return hash;
}

/** Exécute une action en signalant attente et erreur. Renvoie true si elle a réussi. */
export function useAction() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const run = useCallback(async (action: () => Promise<void>) => {
    setBusy(true);
    setError(undefined);
    try {
      await action();
      return true;
    } catch (e) {
      setError(e);
      return false;
    } finally {
      setBusy(false);
    }
  }, []);
  return { busy, error, run };
}

export function ErrorText({ error }: { error: unknown }) {
  return error ? <p role="alert" className="error">{messageOf(error)}</p> : null;
}
