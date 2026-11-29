package es.floridex

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID

// The backup file: the whole Floridex (flowers seen, flowers captured with the
// user's photos) in one JSON file the user keeps wherever they like. Progress
// lives only on the phone; this file is how it survives a new phone, and the
// web app writes and reads the same format (docs/development.md, web/src/copia.ts).
//
// Both ways stream: a full Floridex of 1200 px photos is well over 100 MB of
// JSON, more than the heap a phone gives an app if it were parsed whole.

const val FORMATO_COPIA = 1
private const val PREFIJO_FOTO = "data:image/jpeg;base64,"
// The same limit as the web: it only stops absurd input.
private const val MAX_FOTO = 4_000_000

/** The file cannot be read as a Floridex backup. */
class CopiaInvalida : Exception()
/** The file was written by a newer version of the app. */
class CopiaNueva : Exception()
/** A photo of the backup could not be written to the phone. */
class CopiaSinGuardar(causa: Throwable) : Exception(causa)

/** ISO 8601 in UTC with milliseconds, as JavaScript's toISOString writes it. */
private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
fun fechaIso(ms: Long): String = ISO.format(Instant.ofEpochMilli(ms))

/** The backup's file name, dated like the web's. */
fun nombreCopia(ahora: Long = System.currentTimeMillis()) = "floridex-copia-${fechaIso(ahora).take(10)}.json"

/** Any offset is accepted, as the web's Date.parse does; a date alone is midnight UTC, a time without offset is local. */
private fun fechaDe(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
    ?: runCatching { LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
    ?: runCatching { LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()

/** Writes the backup: captures with their photos, and seen flowers. */
fun escribirCopia(salida: OutputStream, capturas: Collection<Captura>, vistas: Map<String, Long>, ahora: Long = System.currentTimeMillis()) {
    val w = JsonWriter(salida.bufferedWriter())
    w.beginObject()
    w.name("app").value("floridex")
    w.name("formato").value(FORMATO_COPIA.toLong())
    w.name("creada").value(fechaIso(ahora))
    w.name("vistas").beginArray()
    for ((k, f) in vistas) w.beginObject().name("key").value(k).name("fecha").value(fechaIso(f)).endObject()
    w.endArray()
    w.name("capturas").beginArray()
    // One photo in memory at a time.
    for (c in capturas) {
        w.beginObject()
        w.name("key").value(c.clave)
        w.name("fecha").value(fechaIso(c.fecha))
        w.name("foto").value(PREFIJO_FOTO + Base64.getEncoder().encodeToString(c.foto.readBytes()))
        w.name("coincidencia")
        // As a Number, a float is written as it reads (0.93, not 0.9300000071525574).
        if (c.coincidencia == null) w.nullValue() else w.value(c.coincidencia as Number)
        w.endObject()
    }
    w.endArray()
    w.endObject()
    w.flush()
}

/** What a backup adds to this phone: new captures, their photos already in the progress folder, and new seen flowers. */
class Recuperada(val capturas: Map<String, Captura>, val vistas: Map<String, Long>)

/**
 * Reads a backup and keeps only what it adds: a flower already captured or
 * seen on the phone keeps what the phone has. Entries for flowers the model
 * does not know ([conocidas]), or that are malformed, are skipped; a file that
 * is not a backup throws [CopiaInvalida], a newer format [CopiaNueva]. The
 * photos of new captures are written to [dir]; if anything fails, those
 * written are deleted again, so the phone is left as it was.
 */
fun recuperarCopia(entrada: InputStream, conocidas: Set<String>, capturadas: Set<String>, vistas: Set<String>, dir: File): Recuperada {
    val nuevasCapturas = LinkedHashMap<String, Captura>()
    val nuevasVistas = LinkedHashMap<String, Long>()
    try {
        val r = JsonReader(entrada.bufferedReader())
        var app: String? = null
        var formato: Double? = null
        var capturasLeidas = false
        var vistasLeidas = false
        if (r.peek() != JsonToken.BEGIN_OBJECT) throw CopiaInvalida()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "app" -> app = r.texto()
                "formato" -> {
                    formato = if (r.peek() == JsonToken.NUMBER) r.nextDouble() else null.also { r.skipValue() }
                    // Checked as soon as it is read (both apps write it first), so a newer file is refused before its entries are read.
                    formato?.let { if (it == Math.floor(it) && it > FORMATO_COPIA) throw CopiaNueva() }
                }
                "capturas" -> {
                    if (r.peek() != JsonToken.BEGIN_ARRAY) throw CopiaInvalida()
                    capturasLeidas = true
                    r.beginArray()
                    while (r.hasNext()) {
                        val c = leerCaptura(r, conocidas) ?: continue
                        if (c.clave in capturadas || c.clave in nuevasCapturas) continue
                        nuevasCapturas[c.clave] = Captura(c.clave, c.fecha, guardarFoto(c.foto, dir), c.coincidencia)
                    }
                    r.endArray()
                }
                "vistas" -> {
                    if (r.peek() != JsonToken.BEGIN_ARRAY) throw CopiaInvalida()
                    vistasLeidas = true
                    r.beginArray()
                    while (r.hasNext()) {
                        val (k, f) = leerVista(r, conocidas) ?: continue
                        if (k in vistas || k in nuevasVistas) continue
                        nuevasVistas[k] = f
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        if (r.peek() != JsonToken.END_DOCUMENT) throw CopiaInvalida()
        val f = formato
        if (app != "floridex" || f == null || f != Math.floor(f) || !capturasLeidas || !vistasLeidas) throw CopiaInvalida()
    } catch (e: Exception) {
        nuevasCapturas.values.forEach { it.foto.delete() }
        throw when (e) {
            is CopiaNueva, is CopiaSinGuardar -> e
            else -> CopiaInvalida()
        }
    }
    return Recuperada(nuevasCapturas, nuevasVistas)
}

private class CapturaLeida(val clave: String, val fecha: Long, val foto: ByteArray, val coincidencia: Float?)

/** A string, or null (the value skipped) when it is something else. */
private fun JsonReader.texto(): String? = if (peek() == JsonToken.STRING) nextString() else null.also { skipValue() }

/** One capture of the file, or null when it is not an object, its flower is unknown or it is malformed. */
private fun leerCaptura(r: JsonReader, conocidas: Set<String>): CapturaLeida? {
    if (r.peek() != JsonToken.BEGIN_OBJECT) return null.also { r.skipValue() }
    var clave: String? = null
    var fecha: Long? = null
    var foto: String? = null
    // Null is a flower the user picked among the candidates; absent, or anything else, is malformed.
    var conCoincidencia = false
    var coincidencia: Double? = null
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "key" -> clave = r.texto()
            "fecha" -> fecha = r.texto()?.let(::fechaDe)
            "foto" -> foto = r.texto()
            "coincidencia" -> when (r.peek()) {
                JsonToken.NUMBER -> { conCoincidencia = true; coincidencia = r.nextDouble() }
                JsonToken.NULL -> { conCoincidencia = true; coincidencia = null; r.nextNull() }
                else -> { conCoincidencia = false; r.skipValue() }
            }
            else -> r.skipValue()
        }
    }
    r.endObject()
    if (clave == null || clave !in conocidas || fecha == null || !conCoincidencia) return null
    if (coincidencia != null && coincidencia !in 0.0..1.0) return null
    if (foto == null || !foto.startsWith(PREFIJO_FOTO) || foto.length > MAX_FOTO) return null
    val bytes = runCatching { Base64.getDecoder().decode(foto.substring(PREFIJO_FOTO.length)) }.getOrNull()
    if (bytes == null || bytes.isEmpty()) return null
    return CapturaLeida(clave, fecha, bytes, coincidencia?.toFloat())
}

/** One seen flower of the file, or null when it is not an object, its flower is unknown or it is malformed. */
private fun leerVista(r: JsonReader, conocidas: Set<String>): Pair<String, Long>? {
    if (r.peek() != JsonToken.BEGIN_OBJECT) return null.also { r.skipValue() }
    var clave: String? = null
    var fecha: Long? = null
    r.beginObject()
    while (r.hasNext()) {
        when (r.nextName()) {
            "key" -> clave = r.texto()
            "fecha" -> fecha = r.texto()?.let(::fechaDe)
            else -> r.skipValue()
        }
    }
    r.endObject()
    if (clave == null || clave !in conocidas || fecha == null) return null
    return clave to fecha
}

/** A restored photo, next to the progress file like a captured one. */
private fun guardarFoto(bytes: ByteArray, dir: File): File {
    val f = File(dir, "${UUID.randomUUID()}.jpg")
    try {
        f.writeBytes(bytes)
    } catch (e: Exception) {
        f.delete()
        throw CopiaSinGuardar(e)
    }
    return f
}
