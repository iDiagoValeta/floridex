package es.floridex

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * The backup file, without the interface: what Android writes, what it reads
 * from a file written by the web app, which entries it skips, which files it
 * refuses, and that restoring only adds. An instrumented test because the
 * reader streams with android.util.JsonReader, which the JVM does not have.
 */
@RunWith(AndroidJUnit4::class)
class CopiaTest {
    private lateinit var dir: File
    private val conocidas = setOf("Rosa", "Bellis perennis", "Tulipa", "Helianthus annuus")
    // Not a real photo: the format carries the bytes, whatever they are.
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    private val foto = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)

    @Before
    fun preparar() {
        dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "copia-prueba").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun limpiar() {
        dir.deleteRecursively()
    }

    private fun leer(texto: String, capturadas: Set<String> = emptySet(), vistas: Set<String> = emptySet()) =
        recuperarCopia(texto.byteInputStream(), conocidas, capturadas, vistas, dir)

    private fun fotos() = dir.listFiles().orEmpty().filter { it.name.endsWith(".jpg") }

    private inline fun <reified T : Throwable> falla(f: () -> Unit) {
        val e = runCatching(f).exceptionOrNull()
        assertTrue("esperaba ${T::class.simpleName}, salió $e", e is T)
    }

    @Test
    fun escribeElFormatoYLoLeeDeVuelta() {
        val origen = File(dir, "origen").apply { mkdirs() }
        val f1 = File(origen, "a.jpg").apply { writeBytes(jpeg) }
        val f2 = File(origen, "b.jpg").apply { writeBytes(jpeg + jpeg) }
        val capturas = listOf(Captura("Rosa", 1_777_629_600_000, f1, 0.93f), Captura("Tulipa", 1_777_629_600_123, f2, null))
        val vistas = mapOf("Bellis perennis" to 1_777_716_000_000L)
        val salida = ByteArrayOutputStream()
        escribirCopia(salida, capturas, vistas, ahora = 1_796_558_400_000)

        // The fields and shapes of docs/development.md, as the web writes them.
        val o = JSONObject(salida.toString(Charsets.UTF_8.name()))
        assertEquals("floridex", o.getString("app"))
        assertEquals(1, o.getInt("formato"))
        assertEquals("2026-12-06T12:00:00.000Z", o.getString("creada"))
        val v = o.getJSONArray("vistas").getJSONObject(0)
        assertEquals("Bellis perennis", v.getString("key"))
        assertEquals("2026-05-02T10:00:00.000Z", v.getString("fecha"))
        val c0 = o.getJSONArray("capturas").getJSONObject(0)
        assertEquals("Rosa", c0.getString("key"))
        assertEquals("2026-05-01T10:00:00.000Z", c0.getString("fecha"))
        assertEquals(foto, c0.getString("foto"))
        // Written as the float reads, not as its double expansion.
        assertTrue(salida.toString(), salida.toString().contains("\"coincidencia\":0.93}"))
        val c1 = o.getJSONArray("capturas").getJSONObject(1)
        assertEquals("2026-05-01T10:00:00.123Z", c1.getString("fecha"))
        assertTrue(c1.isNull("coincidencia") && c1.has("coincidencia"))

        val r = recuperarCopia(salida.toByteArray().inputStream(), conocidas, emptySet(), emptySet(), dir)
        assertEquals(listOf("Rosa", "Tulipa"), r.capturas.keys.toList())
        val rosa = r.capturas.getValue("Rosa")
        assertEquals(1_777_629_600_000, rosa.fecha)
        assertEquals(0.93f, rosa.coincidencia)
        assertArrayEquals(jpeg, rosa.foto.readBytes())
        assertEquals(dir, rosa.foto.parentFile)
        assertNull(r.capturas.getValue("Tulipa").coincidencia)
        assertEquals(1_777_629_600_123, r.capturas.getValue("Tulipa").fecha)
        assertArrayEquals(jpeg + jpeg, r.capturas.getValue("Tulipa").foto.readBytes())
        assertEquals(vistas, r.vistas)
    }

    @Test
    fun leeUnaCopiaDeLaWebYSaltaLoQueNoSirve() {
        val png = "data:image/png;base64," + Base64.getEncoder().encodeToString(jpeg)
        val r = leer(
            """
            {"app":"floridex","formato":1,"creada":"2026-11-29T12:00:00.000Z",
             "vistas":[
               {"key":"Bellis perennis","fecha":"2026-05-02T10:00:00.000Z"},
               {"key":"Tulipa","fecha":"2026-05-02T12:00:00+02:00"},
               {"key":"flor que ningún modelo tiene","fecha":"2026-05-02T10:00:00.000Z"},
               {"key":"Helianthus annuus","fecha":"ayer"},
               "no es un objeto"
             ],
             "capturas":[
               {"key":"Rosa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.93,"otro":[1,{"a":2}]},
               {"key":"Tulipa","fecha":"2026-05-01T12:00:00+02:00","foto":"$foto","coincidencia":null},
               {"key":"flor que ningún modelo tiene","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5},
               {"key":"Bellis perennis","fecha":"2026-05-01T10:00:00.000Z","foto":"$png","coincidencia":0.5},
               {"key":"Bellis perennis","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":1.5},
               {"key":"Bellis perennis","fecha":"2026-05-01T10:00:00.000Z","foto":"data:image/jpeg;base64,¡no!","coincidencia":0.5},
               {"key":"Bellis perennis","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto"},
               {"key":"Bellis perennis","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":"0.5"},
               {"key":"Helianthus annuus","fecha":"no es una fecha","foto":"$foto","coincidencia":0.5},
               {"key":42,"fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5}
             ]}
            """,
        )
        assertEquals(setOf("Rosa", "Tulipa"), r.capturas.keys)
        assertEquals(1_777_629_600_000, r.capturas.getValue("Rosa").fecha)
        // Any offset: 12:00 at +02:00 is 10:00 UTC.
        assertEquals(1_777_629_600_000, r.capturas.getValue("Tulipa").fecha)
        assertEquals(mapOf("Bellis perennis" to 1_777_716_000_000L, "Tulipa" to 1_777_716_000_000L), r.vistas)
        // Only the accepted captures leave a photo behind.
        assertEquals(2, fotos().size)
    }

    @Test
    fun soloAnade() {
        val r = leer(
            """
            {"app":"floridex","formato":1,"creada":"2026-11-29T12:00:00.000Z",
             "capturas":[
               {"key":"Rosa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5},
               {"key":"Tulipa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5},
               {"key":"Tulipa","fecha":"2026-06-01T10:00:00.000Z","foto":"$foto","coincidencia":0.9}
             ],
             "vistas":[
               {"key":"Bellis perennis","fecha":"2026-05-02T10:00:00.000Z"},
               {"key":"Helianthus annuus","fecha":"2026-05-02T10:00:00.000Z"}
             ]}
            """,
            capturadas = setOf("Rosa"),
            vistas = setOf("Bellis perennis"),
        )
        // What the phone has stays; a key twice in the file counts once, the first.
        assertEquals(setOf("Tulipa"), r.capturas.keys)
        assertEquals(0.5f, r.capturas.getValue("Tulipa").coincidencia)
        assertEquals(setOf("Helianthus annuus"), r.vistas.keys)
        assertEquals(1, fotos().size)

        val nada = leer("""{"app":"floridex","formato":1,"capturas":[{"key":"Rosa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5}],"vistas":[]}""", capturadas = setOf("Rosa"))
        assertTrue(nada.capturas.isEmpty() && nada.vistas.isEmpty())
        assertEquals(1, fotos().size)
    }

    @Test
    fun rechazaLoQueNoEsUnaCopia() {
        falla<CopiaInvalida> { leer("esto no es json") }
        falla<CopiaInvalida> { leer("") }
        falla<CopiaInvalida> { leer("[]") }
        falla<CopiaInvalida> { leer("""{"app":"otra","formato":1,"capturas":[],"vistas":[]}""") }
        falla<CopiaInvalida> { leer("""{"app":"floridex","formato":1.5,"capturas":[],"vistas":[]}""") }
        falla<CopiaInvalida> { leer("""{"app":"floridex","formato":"1","capturas":[],"vistas":[]}""") }
        falla<CopiaInvalida> { leer("""{"app":"floridex","formato":1,"vistas":[]}""") }
        falla<CopiaInvalida> { leer("""{"app":"floridex","formato":1,"capturas":{},"vistas":[]}""") }
        falla<CopiaNueva> { leer("""{"app":"floridex","formato":2,"creada":"2027-01-01T00:00:00.000Z","capturas":[],"vistas":[]}""") }
        // Cut short after a capture: its photo, already written, is deleted again.
        falla<CopiaInvalida> { leer("""{"app":"floridex","formato":1,"capturas":[{"key":"Rosa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5},""") }
        // The header after the entries is still checked, and the photos go if it is wrong.
        falla<CopiaInvalida> { leer("""{"capturas":[{"key":"Rosa","fecha":"2026-05-01T10:00:00.000Z","foto":"$foto","coincidencia":0.5}],"vistas":[],"app":"otra","formato":1}""") }
        assertEquals(0, fotos().size)
    }

    @Test
    fun nombreConLaFechaDeHoy() {
        assertEquals("floridex-copia-2026-12-06.json", nombreCopia(1_796_558_400_000))
    }
}
