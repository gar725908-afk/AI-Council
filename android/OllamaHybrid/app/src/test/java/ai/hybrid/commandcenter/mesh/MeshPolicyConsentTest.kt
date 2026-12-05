package ai.hybrid.commandcenter.mesh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeshPolicyConsentTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("nexus_mesh", 0)

    @Before fun clearPreferences() { prefs.edit().clear().commit() }
    @After fun clearAgain() { prefs.edit().clear().commit() }

    @Test
    fun missingOrOutdatedConsentDefaultsToOff() {
        assertEquals(MeshProfile.OFF, MeshPolicy.load(context).profile)
        assertEquals(0, MeshPolicy.load(context).consentVersion)

        prefs.edit().putString("profile", MeshProfile.PERFORMANCE.name).putInt("consent_version", 0).commit()
        assertEquals(MeshProfile.OFF, MeshPolicy.load(context).profile)
        assertEquals(0, MeshPolicy.load(context).consentVersion)
    }

    @Test
    fun explicitProfileSelectionPersistsVersionAndCanBeRevoked() {
        MeshPolicy.save(context, MeshProfile.BALANCED)
        val enabled = MeshPolicy.load(context)
        assertEquals(MeshProfile.BALANCED, enabled.profile)
        assertEquals(MeshPolicy.CONSENT_VERSION, enabled.consentVersion)

        MeshPolicy.save(context, MeshProfile.OFF)
        val disabled = MeshPolicy.load(context)
        assertEquals(MeshProfile.OFF, disabled.profile)
        assertTrue(disabled.evaluate(MeshOp.INFERENCE_RUN, 10, MeshPolicy.DeviceState(90, true, true, 0, 0)) is MeshPolicy.Verdict.Deny)
    }
}
