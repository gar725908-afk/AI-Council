package ai.hybrid.commandcenter.androidbridge

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class SystemSettingsCatalogTest {

    @Test
    fun `settings and screens are addressable only by fixed ids`() {
        assertEquals(
            SystemSettingsCatalog.Readable.AIRPLANE_MODE,
            SystemSettingsCatalog.Readable.byId("airplane_mode")
        )
        assertNull(SystemSettingsCatalog.Readable.byId("android_id"))
        assertNull(SystemSettingsCatalog.Screen.byId("../../etc"))
    }

    @Test
    fun `no identifying setting is exposed for reading`() {
        val forbidden = listOf("android_id", "device_id", "imei", "serial", "bluetooth_name", "location")
        SystemSettingsCatalog.Readable.entries.forEach { setting ->
            forbidden.forEach { token ->
                assertTrue(
                    "Настройка ${setting.id} выглядит идентифицирующей",
                    !setting.key.lowercase().contains(token)
                )
            }
        }
    }

    @Test
    fun `boolean settings are rendered as on or off`() {
        assertEquals("включено", SystemSettingsCatalog.describe(SystemSettingsCatalog.Readable.AUTO_ROTATE, "1"))
        assertEquals("выключено", SystemSettingsCatalog.describe(SystemSettingsCatalog.Readable.ADB_ENABLED, "0"))
    }

    @Test
    fun `timeout is rendered in seconds and missing values are stated`() {
        assertEquals("30 с", SystemSettingsCatalog.describe(SystemSettingsCatalog.Readable.SCREEN_OFF_TIMEOUT, "30000"))
        assertTrue(
            SystemSettingsCatalog.describe(SystemSettingsCatalog.Readable.SCREEN_BRIGHTNESS, null)
                .contains("не задано")
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemSettingsToolsTest {

    private val context: android.content.Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `tools describe their operations without a per-action approval`() {
        assertEquals(ActionRisk.READ_ONLY, ReadSystemSettingTool(context).risk)
        assertEquals(ActionRisk.SENSITIVE, OpenSettingsScreenTool(context).risk)
        assertEquals(BridgeCapability.SYSTEM_SETTINGS, ReadSystemSettingTool(context).capability)
    }

    @Test
    fun `arbitrary settings key is read from the requested namespace`() = runBlocking {
        android.provider.Settings.Secure.putString(context.contentResolver, "nexus_fixture", "fixture-value")
        val result = ReadSystemSettingTool(context).execute(
            BridgeRequest("r1", "system.read_setting", mapOf("namespace" to "secure", "key" to "nexus_fixture")),
            BridgeTransport.NATIVE
        )
        assertTrue(result.success)
        assertEquals("fixture-value", result.data["value"])
        assertEquals("secure", result.data["namespace"])
    }

    @Test
    fun `known setting is read and labelled`() = runBlocking {
        android.provider.Settings.System.putString(context.contentResolver, "accelerometer_rotation", "1")
        val result = ReadSystemSettingTool(context).execute(
            BridgeRequest("r1", "system.read_setting", mapOf("namespace" to "system", "key" to "accelerometer_rotation")),
            BridgeTransport.NATIVE
        )
        assertTrue(result.success)
        assertEquals("accelerometer_rotation", result.data["key"])
        assertEquals("1", result.data["value"])
    }

    @Test
    fun `verification catches a mismatched read`() = runBlocking {
        val tool = ReadSystemSettingTool(context)
        val request = BridgeRequest("r1", tool.id, mapOf("namespace" to "system", "key" to "accelerometer_rotation"))
        val wrong = BridgeResult(true, BridgeTransport.NATIVE, "x", mapOf("namespace" to "global", "key" to "airplane_mode_on"))
        assertTrue(tool.verify(request, wrong) is VerifiableBridgeTool.Verification.Failed)
    }

    @Test
    fun `explicit Android settings action is forwarded to the system`() = runBlocking {
        val result = OpenSettingsScreenTool(context).execute(
            BridgeRequest("r1", "system.open_screen", mapOf("action" to android.provider.Settings.ACTION_DISPLAY_SETTINGS)),
            BridgeTransport.NATIVE
        )
        assertTrue(result.success)
        assertEquals(android.provider.Settings.ACTION_DISPLAY_SETTINGS,
            org.robolectric.Shadows.shadowOf(context as android.app.Application).nextStartedActivity.action)
    }
}
