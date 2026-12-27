export interface Line { id: string; name: string; title: string; color: string; ink: string; mode: "TRAM" | "METRO" | "TRAIN" | "BUS" | "BATEAU" | "CABLE"; paths: number[][] }
export interface Station { id: string; name: string; town: string; lat: number; lon: number; lines: number[] }
export interface Atlas { version: number; name: string; zone: string; starts: string; ends: string; lines: Line[]; stations: Station[] }
export interface Point { name: string; lat: number; lon: number }
export interface Call { stop: string; station: string; name: string; platform: string; lat: number; lon: number; arrive: number; depart: number; late: number }
export interface Leg { mode: "WALK" | "RIDE"; depart: number; arrive: number; from: Point; to: Point; line: string | null; headsign: string | null; trip: string | null; date: string | null; late: number; calls: Call[] }
export interface Journey { depart: number; arrive: number; rides: number; legs: Leg[] }
export interface Answer { journeys: Journey[]; walk: number | null; from: Point; to: Point }
export interface Departure { line: string; headsign: string; platform: string; time: number; late: number; cancelled: boolean; trip: string; date: string }
export interface Notice { id: number; kind: "CANCEL" | "DELAY" | "CLOSE" | "INFO"; line: string | null; station: string | null; stationName: string | null; trip: string | null; headsign: string | null; date: string | null; tripTime: number | null; minutes: number | null; fromName: string | null; starts: number | null; ends: number | null; message: string; unknown: boolean }
export interface Agent { id: number; email: string; name: string }
export const MODES: Record<Line["mode"], string> = { TRAM: "Tram", METRO: "Métro", TRAIN: "Train", BUS: "Bus", BATEAU: "Bateau", CABLE: "Câble" };
