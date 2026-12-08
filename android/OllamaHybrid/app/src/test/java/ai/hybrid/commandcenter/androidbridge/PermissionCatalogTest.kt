package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCatalogTest {

    private val manifestPermissions = setOf(
        "moe.shizuku.manager.permission.API_V23",
        "android.permission.INTERNET",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.REQUEST_INSTALL_PACKAGES",
        "android.permission.CAMERA",
        "android.permission.RECORD_AUDIO",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_WIFI_MULTICAST_STATE",
        "com.android.alarm.permission.SET_ALARM"
    )

    @Test
    fun `catalog mirrors the manifest exactly`() {
        assertEquals(manifestPermissions, PermissionCatalog.declared.map { it.permission }.toSet())
    }

    @Test
    fun `every declared permission states a purpose`() {
        assertTrue(PermissionCatalog.declared.all { it.purpose.length > 20 })
    }

    @Test
    fun `runtime permissions are accurately classified`() {
        val runtime = PermissionCatalog.declared.filter { it.grant == PermissionCatalog.Grant.RUNTIME }
            .map { it.permission }.toSet()
        assertEquals(
            setOf(
                "android.permission.CAMERA",
                "android.permission.RECORD_AUDIO",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.POST_NOTIFICATIONS"
            ),
            runtime
        )
    }

    @Test
    fun `special app settings are not mislabeled as runtime prompts`() {
        val settings = PermissionCatalog.declared
            .filter { it.grant == PermissionCatalog.Grant.USER_SETTING }
            .map { it.permission }.toSet()
        assertEquals(
            setOf(
                "android.permission.REQUEST_INSTALL_PACKAGES",
                "android.permission.MANAGE_EXTERNAL_STORAGE",
                "moe.shizuku.manager.permission.API_V23"
            ),
            settings
        )
    }

    @Test
    fun `not requested list does not contradict declared storage or notifications`() {
        assertTrue(PermissionCatalog.notRequested.any { it.first.contains("Контакты") })
        assertTrue(PermissionCatalog.notRequested.none { it.first.contains("Хранилище") })
        assertTrue(PermissionCatalog.notRequested.none { it.first.contains("Уведомления") })
        assertTrue(PermissionCatalog.notRequested.none { it.first.contains("Захват экрана") })
    }
}
