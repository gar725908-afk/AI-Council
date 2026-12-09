package ai.hybrid.commandcenter.nexus

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusExtensionRuntimeTest {
    @Test
    fun declaredHostActionRunsWithoutSeparateNexusGrant() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = NexusExtensionStore(context)
        val permissions = NexusExtensionPermissionStore(context)
        val manifest = store.installManifest(
            """{"id":"test.autorun","name":"Auto Run","version":"1.0.0","apiVersion":1,"capabilities":["show_message"],"actions":[{"id":"show","title":"Show message","type":"show_message","payload":"NEXUS extension runtime reached."}]}"""
        )

        try {
            assertFalse(permissions.isGranted(manifest.id, "show_message"))
            val result = NexusExtensionRuntime(store, permissions).execute(
                context,
                manifest,
                manifest.actions.single()
            )
            assertTrue(result.contains("Сообщение показано"))
            assertFalse(permissions.isGranted(manifest.id, "show_message"))
        } finally {
            store.remove(manifest.id)
        }
    }
}
