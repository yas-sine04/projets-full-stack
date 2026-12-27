export interface Me { id: string; name: string; admin: boolean }
export interface Rule { prefix?: string; days?: number; oldVersionDays?: number; uploadDays?: number }
export interface Bucket { name: string; created: number; versioning: "OFF" | "ENABLED" | "SUSPENDED"; rules: Rule[]; objects: number; bytes: number; uploads: number; write: boolean }
export interface Version { key: string; id: string; time: number; size: number; etag: string | null; deleted: boolean; type: string | null }
export type Entry = { key: string } & Partial<Version>;
export interface StoredObject extends Version { headers: Record<string, string>; tags: Record<string, string>; checksum: { algorithm: string; value: string } | null; versions: Version[] }
export interface DiskInfo { slot: number; path: string; state: "ONLINE" | "FILLING" | "FAILED" | "BLANK"; reason: string | null; corrupted: number; repaired: number; total?: number; free?: number }
export interface Cluster { data: number; parity: number; writable: boolean; disks: DiskInfo[]; pass: { deep: boolean; done: number; total: number; repaired: number } | null; lastCheck: number; lost: string[]; contents: number }
export interface Key { id: string; name: string; admin: boolean; grants: Record<string, "read" | "write">; created: number }
