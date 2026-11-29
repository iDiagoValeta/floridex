// The backup file: the whole Floridex (flowers seen, flowers captured with the
// user's photos) in one JSON file the user keeps wherever they like. Progress
// lives only on the device; this file is how it survives a wiped browser or a
// new phone. Android writes and reads the same format (docs/development.md).
import type { Captura, Vista } from "./almacen";

export const FORMATO = 1;
const PREFIJO_FOTO = "data:image/jpeg;base64,";
// A photo in the app is a 480 px JPEG of about 50 KB; this only stops absurd input.
const MAX_FOTO = 4_000_000;

export type Copia = { app: "floridex"; formato: number; creada: string; vistas: Vista[]; capturas: Captura[] };

/** The file cannot be read as a Floridex backup. */
export class CopiaInvalida extends Error {}
/** The file was written by a newer version of the app. */
export class CopiaNueva extends Error {}

export function crear(capturas: Iterable<Captura>, vistas: Iterable<Vista>, ahora = new Date()): Copia {
  return { app: "floridex", formato: FORMATO, creada: ahora.toISOString(), vistas: [...vistas], capturas: [...capturas] };
}

const fecha = (x: unknown): string | null => {
  if (typeof x !== "string") return null;
  const t = Date.parse(x);
  return Number.isNaN(t) ? null : new Date(t).toISOString();
};

/**
 * Reads a backup. Entries for flowers this app does not know, or that are
 * malformed, are skipped rather than failing the whole file.
 */
export function leer(texto: string, conocidas: Set<string>): { capturas: Captura[]; vistas: Vista[] } {
  let o: unknown;
  try {
    o = JSON.parse(texto);
  } catch {
    throw new CopiaInvalida();
  }
  if (typeof o !== "object" || o === null) throw new CopiaInvalida();
  const c = o as Record<string, unknown>;
  if (c.app !== "floridex" || !Number.isInteger(c.formato) || !Array.isArray(c.capturas) || !Array.isArray(c.vistas)) throw new CopiaInvalida();
  if ((c.formato as number) > FORMATO) throw new CopiaNueva();

  const capturas: Captura[] = [];
  for (const x of c.capturas as Record<string, unknown>[]) {
    if (typeof x !== "object" || x === null) continue;
    const f = fecha(x.fecha);
    const { key, foto, coincidencia } = x;
    if (typeof key !== "string" || !conocidas.has(key) || !f) continue;
    if (typeof foto !== "string" || !foto.startsWith(PREFIJO_FOTO) || foto.length > MAX_FOTO) continue;
    if (coincidencia !== null && (typeof coincidencia !== "number" || !(coincidencia >= 0 && coincidencia <= 1))) continue;
    capturas.push({ key, fecha: f, foto, coincidencia });
  }
  const vistas: Vista[] = [];
  for (const x of c.vistas as Record<string, unknown>[]) {
    if (typeof x !== "object" || x === null) continue;
    const f = fecha(x.fecha);
    if (typeof x.key !== "string" || !conocidas.has(x.key) || !f) continue;
    vistas.push({ key: x.key, fecha: f });
  }
  return { capturas, vistas };
}
