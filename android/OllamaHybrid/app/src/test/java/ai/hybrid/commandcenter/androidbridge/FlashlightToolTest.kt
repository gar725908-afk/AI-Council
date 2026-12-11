package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FlashlightToolTest {
    @Test
    fun usesCameraServiceEvenWhenCameraPermissionIsNotGranted() = runBlocking {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun checkSelfPermission(permission: String) = PackageManager.PERMISSION_DENIED

            override fun getSystemService(name: String): Any? =
                if (name == Context.CAMERA_SERVICE) null else super.getSystemService(name)
        }
        val tool = FlashlightTool(context)
        val result = tool.execute(
            BridgeRequest("torch", tool.id, mapOf("enabled" to "true")),
            BridgeTransport.NATIVE
        )
        assertEquals("E_CAMERA_SERVICE", result.errorCode)
    }
}
