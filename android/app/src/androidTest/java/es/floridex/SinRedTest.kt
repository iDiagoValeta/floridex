package es.floridex

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Photos and progress never leave the phone: the app must not be able to use
 * the network, and no library may start its own telemetry. A dependency
 * update brought both once (ONNX Runtime 1.32); this catches the next one.
 */
@RunWith(AndroidJUnit4::class)
class SinRedTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sinPermisosDeRedNiTelemetria() {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS)
        val permisos = info.requestedPermissions.orEmpty().toList()
        assertTrue("the app still needs the camera", android.Manifest.permission.CAMERA in permisos)
        for (p in listOf(android.Manifest.permission.INTERNET, android.Manifest.permission.ACCESS_NETWORK_STATE)) {
            assertFalse("$p is requested: $permisos", p in permisos)
        }
        val proveedores = info.providers.orEmpty().map { it.name }
        assertFalse("a telemetry provider is declared: $proveedores", proveedores.any { "elemetry" in it })
    }
}
