import { useCallback, useEffect, useRef, useState } from "react";

export const messageOf = (error: unknown) => (error instanceof Error ? error.message : "Une erreur est survenue.");

/** Charge une ressource, la recharge au retour sur l'onglet et toutes les 30 s, et ignore les réponses périmées. */
export function useLoad<T>(load: () => Promise<T>, key: string) {
  const [state, setState] = useState<{ key: string; data?: T; error?: string }>({ key });
  const latest = useRef(0);
  const loadRef = useRef(load);
  loadRef.current = load;

  const reload = useCallback(async () => {
    const call = ++latest.current;
    try {
      const data = await loadRef.current();
      if (call === latest.current) setState({ key, data });
    } catch (error) {
      if (call === latest.current) setState((s) => ({ key, data: s.key === key ? s.data : undefined, error: messageOf(error) }));
    }
  }, [key]);

  useEffect(() => {
    void reload();
    const refresh = () => document.visibilityState === "visible" && void reload();
    const timer = setInterval(refresh, 30_000);
    document.addEventListener("visibilitychange", refresh);
    return () => {
      latest.current++;
      clearInterval(timer);
      document.removeEventListener("visibilitychange", refresh);
    };
  }, [reload]);

  return { data: state.key === key ? state.data : undefined, error: state.key === key ? state.error : undefined, reload };
}

/** État d'envoi d'un formulaire : occupé, message d'erreur, et exécution protégée. */
export function useSubmit() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  async function submit(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, submit };
}

export function useHash(): string {
  const [hash, setHash] = useState(location.hash);
  useEffect(() => {
    const update = () => setHash(location.hash);
    addEventListener("hashchange", update);
    return () => removeEventListener("hashchange", update);
  }, []);
  return hash;
}
