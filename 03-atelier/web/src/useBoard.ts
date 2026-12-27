import { useCallback, useEffect, useRef, useState } from "react";
import { api, ApiError, type BoardEvent, type Change, messageOf, signedOut } from "./api";
import { abandon, begin, confirm, ingest, restart, type Sync, visible } from "./sync";

const GONE = 4404;
const SIGNED_OUT = 4401;

/** Un tableau tenu à jour en direct. `gone` : supprimé, ou accès retiré. */
export function useBoard(id: number) {
  const [sync, setSync] = useState<Sync>();
  const [gone, setGone] = useState(false);
  const [online, setOnline] = useState(true);
  const [error, setError] = useState("");
  const latest = useRef<Sync>(undefined);
  const nextKey = useRef(1);

  // La référence fait foi : plusieurs messages peuvent arriver entre deux rendus.
  const change = useCallback((next: (s: Sync | undefined) => Sync | undefined) => {
    latest.current = next(latest.current);
    setSync(latest.current);
  }, []);

  useEffect(() => {
    let stopped = false;
    let socket: WebSocket | undefined;
    let retry: ReturnType<typeof setTimeout> | undefined;
    let gap: ReturnType<typeof setTimeout> | undefined;
    let failures = 0;

    async function snapshot() {
      const board = await api.board(id);
      if (!stopped) change((s) => restart(s, board));
    }

    // Un trou qui ne se comble pas de lui-même impose de repartir d'un état complet.
    function watchGap() {
      if (gap || !latest.current?.early.length) return;
      gap = setTimeout(() => {
        gap = undefined;
        if (latest.current?.early.length) void snapshot().catch(() => {}).then(watchGap);
      }, 3000);
    }

    function later() {
      if (stopped) return;
      setOnline(false);
      failures++;
      // Attente croissante et désynchronisée, pour ménager un serveur qui redémarre.
      retry = setTimeout(connect, Math.min(15_000, 500 * 2 ** failures) * (0.5 + Math.random() / 2));
    }

    async function connect() {
      try {
        if (!latest.current) await snapshot();
      } catch (e) {
        if (stopped) return;
        if (e instanceof ApiError && e.status === 404) return setGone(true);
        if (e instanceof ApiError && e.status === 401) return;
        setError(messageOf(e));
        return later();
      }
      if (stopped) return;
      setError("");
      const url = new URL(`/api/boards/${id}/live?since=${latest.current!.board.seq}`, location.href);
      url.protocol = url.protocol.replace("http", "ws");
      socket = new WebSocket(url);
      socket.onopen = () => {
        failures = 0;
        setOnline(true);
      };
      socket.onmessage = (message) => {
        change((s) => s && ingest(s, JSON.parse(message.data) as BoardEvent));
        watchGap();
      };
      socket.onclose = ({ code }) => {
        if (stopped) return;
        if (code === GONE) setGone(true);
        else if (code === SIGNED_OUT) signedOut();
        else later();
      };
    }

    void connect();
    return () => {
      stopped = true;
      clearTimeout(retry);
      clearTimeout(gap);
      socket?.close();
    };
  }, [id, change]);

  /** Envoie une écriture. Si son effet est prévisible (`optimistic`), il s'affiche sans attendre. */
  const write = useCallback(
    async (send: () => Promise<BoardEvent>, optimistic?: Change): Promise<BoardEvent> => {
      const key = nextKey.current++;
      if (optimistic) change((s) => s && begin(s, key, optimistic));
      try {
        const event = await send();
        change((s) => s && confirm(s, key, event));
        return event;
      } catch (e) {
        change((s) => s && abandon(s, key));
        throw e;
      }
    },
    [change],
  );

  return { board: sync && visible(sync), gone, online, error, write };
}
export type Write = ReturnType<typeof useBoard>["write"];
