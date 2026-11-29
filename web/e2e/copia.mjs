// End-to-end check of the backup file.
//
//   node e2e/copia.mjs <url> <out dir>
//
// Needs no sample photos. In Chromium (desktop, download) and WebKit as an
// iPhone (share sheet, stubbed; Chromium with iPhone emulation when WebKit
// cannot start, as docs/development.md explains): a Floridex with two captures and
// one seen flower is saved, wiped and restored; restoring again adds nothing;
// a file in Android's style (an unknown flower, a broken photo, a date with
// an offset) adds only its valid entries; a file that is not a backup, and
// one from a newer version, are refused. Exits 1 on any failure.
import { chromium, devices, webkit } from "playwright";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const [url, out] = process.argv.slice(2);
mkdirSync(out, { recursive: true });
const config = JSON.parse(readFileSync(new URL("../../shared/modelo/config.json", import.meta.url), "utf8"));
const fichas = JSON.parse(readFileSync(new URL("../../shared/floridex.json", import.meta.url), "utf8"));
const etiquetas = new Set(Object.values(config.id2label));
const [a, b, c, d] = fichas.filter((f) => etiquetas.has(f.key)).map((f) => f.key);

// Records the file handed to the share sheet instead of opening it.
function compartirFalso() {
  navigator.canShare = () => true;
  navigator.share = async ({ files }) => {
    window.__compartido = await files[0].text();
  };
}

async function probar(nombre, browserType, contexto, compartir) {
  const fallos = [];
  const ok = (cond, msg) => {
    if (!cond) fallos.push(msg);
  };
  const browser = await browserType.launch();
  const ctx = await browser.newContext({ ...contexto, reducedMotion: "reduce", acceptDownloads: true });
  if (compartir) await ctx.addInitScript(compartirFalso);
  const page = await ctx.newPage();
  const errores = [];
  page.on("pageerror", (e) => errores.push(String(e)));

  const cargar = async () => {
    await page.goto(url);
    // The page says "0" before the cards load and "000" with no model: wait for the real total.
    await page.waitForFunction(() => Number(document.getElementById("total").textContent) > 0);
  };
  const marcador = () => page.evaluate(() => [document.getElementById("capturadas").textContent, document.getElementById("vistas").textContent].join(","));
  const esperarMarcador = async (esperado, msg) => {
    const m = await marcador();
    ok(m === esperado, `${msg}: ${m}`);
  };
  const dialogo = () => page.locator("#dialogo-texto").textContent();
  const elegir = async (opcion) => {
    await page.click("#copia");
    await page.locator(".opcion", { hasText: opcion }).click();
  };
  const recuperar = async (ruta) => {
    const [selector] = await Promise.all([page.waitForEvent("filechooser"), elegir("Recuperar copia")]);
    await selector.setFiles(ruta);
    await page.waitForFunction(() => !document.getElementById("dialogo").hidden && !document.querySelector("#dialogo .opcion"));
    return dialogo();
  };
  // Writes or wipes the app's IndexedDB stores (the app keeps its connection open).
  const tocarBD = (capturas, vistas) =>
    page.evaluate(
      ([capturas, vistas]) =>
        new Promise((ok, ko) => {
          const c = document.createElement("canvas");
          c.width = c.height = 8;
          const foto = c.toDataURL("image/jpeg");
          const r = indexedDB.open("floridex", 2);
          r.onerror = () => ko(r.error);
          r.onsuccess = () => {
            const t = r.result.transaction(["hallazgos", "vistas"], "readwrite");
            const h = t.objectStore("hallazgos");
            const v = t.objectStore("vistas");
            if (!capturas) h.clear(), v.clear();
            for (const key of capturas ?? []) h.put({ key, fecha: "2026-05-01T10:00:00.000Z", foto, coincidencia: 0.93 });
            for (const key of vistas ?? []) v.put({ key, fecha: "2026-05-02T10:00:00.000Z" });
            t.oncomplete = () => ok(r.result.close());
          };
        }),
      [capturas, vistas],
    );

  await cargar();
  await tocarBD([a, b], [c]);
  await cargar();
  await esperarMarcador("002,003", "seeded counters");

  // Save.
  const copia = join(out, `${nombre}.json`);
  if (compartir) {
    await elegir("Guardar copia");
    await page.waitForFunction(() => window.__compartido);
    writeFileSync(copia, await page.evaluate(() => window.__compartido));
  } else {
    const [descarga] = await Promise.all([page.waitForEvent("download"), elegir("Guardar copia")]);
    ok(/^floridex-copia-\d{4}-\d\d-\d\d\.json$/.test(descarga.suggestedFilename()), `file name: ${descarga.suggestedFilename()}`);
    await descarga.saveAs(copia);
  }
  ok((await dialogo()).startsWith("Copia lista: 2 capturas y 1 flor vista."), `after saving: ${await dialogo()}`);
  const guardada = JSON.parse(readFileSync(copia, "utf8"));
  ok(guardada.app === "floridex" && guardada.formato === 1, "format header");
  ok(guardada.capturas.length === 2 && guardada.capturas.every((x) => x.foto.startsWith("data:image/jpeg;base64,") && x.coincidencia === 0.93), "captures in the file");
  ok(guardada.vistas.length === 1 && guardada.vistas[0].key === c && guardada.vistas[0].fecha === "2026-05-02T10:00:00.000Z", "seen flower and its date in the file");
  await page.keyboard.press("Escape");

  // Wipe and restore.
  await tocarBD(null, null);
  await cargar();
  await esperarMarcador("000,000", "wiped counters");
  let t = await recuperar(copia);
  ok(t === "Copia recuperada: 2 capturas nuevas y 1 flor vista nueva.", `restore: ${t}`);
  await esperarMarcador("002,003", "restored counters");
  await page.keyboard.press("Escape");
  await cargar();
  await esperarMarcador("002,003", "restored counters after reload");
  ok((await page.locator(`.fila[data-key="${a}"]`).getAttribute("data-estado")) === "capturada", "restored capture shows as captured");

  t = await recuperar(copia);
  ok(t === "Esa copia no añade nada nuevo a tu Floridex.", `restore twice: ${t}`);
  await page.keyboard.press("Escape");

  // Android's style: dates with an offset, plus entries to skip.
  const foto = guardada.capturas[0].foto;
  const ajena = join(out, `${nombre}-android.json`);
  writeFileSync(
    ajena,
    JSON.stringify({
      app: "floridex",
      formato: 1,
      creada: "2026-11-29T12:00:00Z",
      capturas: [
        { key: d, fecha: "2026-06-01T12:00:00+02:00", foto, coincidencia: null },
        { key: "no existe", fecha: "2026-06-01T10:00:00Z", foto, coincidencia: 0.9 },
        { key: c, fecha: "2026-06-01T10:00:00Z", foto: "data:image/png;base64,AAAA", coincidencia: 0.9 },
      ],
      vistas: [{ key: a, fecha: "2026-06-01T10:00:00Z" }, { key: d, fecha: "no es fecha" }],
    }),
  );
  t = await recuperar(ajena);
  ok(t === "Copia recuperada: 1 captura nueva y 1 flor vista nueva.", `Android-style file: ${t}`);
  await page.keyboard.press("Escape");

  const basura = join(out, `${nombre}-basura.json`);
  writeFileSync(basura, "no es json");
  t = await recuperar(basura);
  ok(t === "Ese archivo no es una copia del Floridex.", `not a backup: ${t}`);
  await page.keyboard.press("Escape");
  const nueva = join(out, `${nombre}-nueva.json`);
  writeFileSync(nueva, JSON.stringify({ ...guardada, formato: 2 }));
  t = await recuperar(nueva);
  ok(t.startsWith("Esa copia es de una versión más nueva"), `newer format: ${t}`);

  ok(!errores.length, `page errors: ${errores.join(" | ")}`);
  await browser.close();
  console.log(`${nombre}: ${fallos.length ? `FAIL\n  ${fallos.join("\n  ")}` : "OK"}`);
  return fallos.length === 0;
}

const r1 = await probar("chromium", chromium, {}, false);
const conWebkit = await webkit.launch().then((b) => b.close().then(() => true), () => false);
if (!conWebkit) console.log("WEBKIT NOT RUN: iPhone pass in Chromium");
const r2 = await probar(conWebkit ? "iphone-webkit" : "iphone-chromium", conWebkit ? webkit : chromium, devices["iPhone 13"], true);
process.exit(r1 && r2 ? 0 : 1);
