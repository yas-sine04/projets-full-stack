import type { Mark } from "./marks";

export interface Account { id: number; email: string; name: string }
export type Role = "READER" | "EDITOR" | "OWNER";
export interface Collection { id: number; name: string; role: Role; documents: number }
export interface Member { id: number; name: string; email: string; role: Role }
export type Type = "OTHER" | "PDF" | "WORD" | "OPEN_DOCUMENT" | "SLIDES" | "HTML" | "TEXT";
export interface Doc { id: number; collectionId: number; title: string; fileName: string; size: number; type: Type; day: string | null; pages: number; status: "PENDING" | "INDEXING" | "READY" | "FAILED"; note: string | null; addedAt: string; addedBy: string | null }
export interface Hit { id: number; title: string; titleMarks: Mark[]; collectionId: number; type: Type; day: string | null; pages: number; page: number | null; snippet: { text: string; offset: number; marks: Mark[] }; cut: boolean }
export interface Count { value: string; label: string | null; count: number }
export interface Answer { total: number; pages: number; hits: Hit[]; collections: Count[]; types: Count[]; years: Count[]; correction: string | null }

export const TYPES: Record<Type, string> = { OTHER: "Autre", PDF: "PDF", WORD: "Word", OPEN_DOCUMENT: "OpenDocument", SLIDES: "Présentation", HTML: "Page web", TEXT: "Texte" };
export const ROLES: Record<Role, string> = { READER: "Lecture", EDITOR: "Modification", OWNER: "Propriétaire" };
