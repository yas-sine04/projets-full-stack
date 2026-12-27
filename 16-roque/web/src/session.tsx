import { createContext, useContext } from "react";
import type { Letters } from "./chess";

export interface Player { id: number; name: string; guest: boolean; letters: Letters }
export interface Rating { rating: number; games: number; uncertain: boolean }
export interface Session {
  me: Player | null; ratings: Record<string, Rating | null> | null;
  reload: () => Promise<void>;
  /** Donne un nom de passage à qui veut jouer sans compte. */
  ensure: () => Promise<Player>;
  signIn: () => void; letters: Letters; setLetters: (l: Letters) => void;
}
export const SessionContext = createContext<Session>(null!);
export const useSession = () => useContext(SessionContext);
/** Un compte, pas un nom de passage. */
export const member = (p: Player | null) => (p && !p.guest ? p : null);
