export interface Account { id: number; email: string; name: string }
export type Role = "READER" | "EDITOR" | "OWNER";
export const ROLES: Record<Role, string> = { READER: "Lecture", EDITOR: "Saisie", OWNER: "Propriétaire" };
export interface Year { id: number; starts: string; ends: string; closedAt: string | null; posted: number; drafts: number }
export interface LedgerAccount { id: number; number: string; name: string }
export interface Book { id: number; name: string; siren: string | null; role: Role; years: Year[]; accounts: LedgerAccount[]; journals: { code: string; name: string }[] }
export interface LineInput { account: string; label: string; debit: number; credit: number }
export interface Line extends LineInput { id: number; accountName: string; letter: string | null }
export interface Entry { id: number; yearId: number; journal: string; day: string; piece: string; label: string; status: "DRAFT" | "POSTED"; version: number; number: number | null; postedAt: string | null; reverses: number | null; reversedBy: number | null; opening: boolean; lines: Line[] }
export interface Draft { journal: string; day: string; piece: string; label: string; lines: LineInput[]; version?: number; key?: string }
export interface Item { number: string; name: string; amount: number }
export interface Section { name: string; items: Item[]; total: number }
export interface Report { assets: Section[]; liabilities: Section[]; balanceTotal: number; income: Section[]; expenses: Section[]; incomeTotal: number; expenseTotal: number; result: number }
export interface Total { id: number; number: string; name: string; debit: number; credit: number }
export interface Row { id: number; entryId: number; number: number | null; journal: string; day: string; piece: string; label: string; debit: number; credit: number; letter: string | null; balance: number }
export interface LedgerDetail { number: string; name: string; rows: Row[]; debit: number; credit: number; suggestions: number[][] }
export interface BankLine { id: number; day: string; label: string; amount: number }
export interface LedgerLine { id: number; entryId: number; number: number; day: string; piece: string; label: string; amount: number }
export interface Waiting { line: BankLine; proposal: LedgerLine[]; sure: boolean; account: string | null }
export interface BankState { ledger: number; onlyLedger: number; onlyBank: number; expected: number; announced: number | null; announcedDay: string | null; waiting: Waiting[]; waitingTotal: number; missing: LedgerLine[]; missingTotal: number; matched: { line: BankLine; entries: LedgerLine[] }[]; sure: number }

/** Ce dont toutes les pages d'une comptabilité ont besoin. */
export interface Context { book: Book; year: Year; canEdit: boolean; reload: () => Promise<void> }
