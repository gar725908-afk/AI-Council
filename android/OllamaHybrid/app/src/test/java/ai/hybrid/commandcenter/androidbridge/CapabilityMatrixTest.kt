package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityMatrixTest {

    private fun inputs(
        notificationsEnabled: Boolean = true,
        shizukuInstalled: Boolean = false,
        accessibilityServiceEnabled: Boolean = false,
        rootProbeAttempted: Boolean = false,
        rootConfirmed: Boolean = false,
        shizukuReady: Boolean = false,
        shizukuUid: Int? = null,
        cameraPermissionGranted: Boolean = false,
        flashAvailable: Boolean = false
    ) = CapabilityInputs(
        sdkInt = 34,
        notificationsEnabled = notificationsEnabled,
        shizukuInstalled = shizukuInstalled,
        accessibilityServiceEnabled = accessibilityServiceEnabled,
        rootProbeAttempted = rootProbeAttempted,
        rootConfirmed = rootConfirmed,
        shizukuReady = shizukuReady,
        shizukuUid = shizukuUid,
        cameraPermissionGranted = cameraPermissionGranted,
        flashAvailable = flashAvailable
    )

    private fun state(states: List<CapabilityState>, capability: BridgeCapability): CapabilityState =
        states.single { it.capability == capability }

    @Test
    fun flashlightCapabilityRequiresHardwareAndCameraPermission() {
        val noFlash = state(CapabilityMatrix.derive(inputs()), BridgeCapability.HARDWARE_CONTROL)
        assertEquals(CapabilityAvailability.UNAVAILABLE, noFlash.availability)

        val permissionMissing = state(
            CapabilityMatrix.derive(inputs(flashAvailable = true)),
            BridgeCapability.HARDWARE_CONTROL
        )
        assertEquals(CapabilityAvailability.PERMISSION_REQUIRED, permissionMissing.availability)

        val ready = state(
            CapabilityMatrix.derive(inputs(flashAvailable = true, cameraPermissionGranted = true)),
            BridgeCapability.HARDWARE_CONTROL
        )
        assertEquals(CapabilityAvailability.AVAILABLE, ready.availability)
        assertEquals(BridgeTransport.NATIVE, ready.transport)
    }

    @Test
    fun `every capability has exactly one row with a reason`() {
        val states = CapabilityMatrix.derive(inputs())
        assertEquals(BridgeCapability.values().size, states.size)
        assertEquals(BridgeCapability.values().toSet(), states.map { it.capability }.toSet())
        assertTrue(states.all { it.reason.isNotBlank() })
    }

    @Test
    fun `standard capabilities are available without root`() {
        val states = CapabilityMatrix.derive(inputs())
        for (capability in listOf(
            BridgeCapability.APP_LAUNCH,
            BridgeCapability.PACKAGE_METADATA,
            BridgeCapability.USER_SELECTED_FILES,
            BridgeCapability.DEVICE_DIAGNOSTICS
        )) {
            val row = state(states, capability)
            assertEquals(CapabilityAvailability.AVAILABLE, row.availability)
            assertEquals(BridgeTransport.NATIVE, row.transport)
        }
    }

    @Test
    fun `disabled notifications require permission instead of pretending`() {
        val states = CapabilityMatrix.derive(inputs(notificationsEnabled = false))
        assertEquals(
            CapabilityAvailability.PERMISSION_REQUIRED,
            state(states, BridgeCapability.NOTIFICATIONS).availability
        )
    }

    @Test
    fun `privileged capabilities are unavailable until root is confirmed`() {
        val states = CapabilityMatrix.derive(inputs())
        for (capability in listOf(
            BridgeCapability.PRIVILEGED_PACKAGE_OPERATIONS,
            BridgeCapability.PRIVILEGED_FILESYSTEM,
            BridgeCapability.PROCESS_INSPECTION
        )) {
            assertEquals(CapabilityAvailability.UNAVAILABLE, state(states, capability).availability)
        }
    }

    @Test
    fun `denied root probe is reported as unavailable with probe context`() {
        val states = CapabilityMatrix.derive(inputs(rootProbeAttempted = true, rootConfirmed = false))
        val row = state(states, BridgeCapability.PRIVILEGED_FILESYSTEM)
        assertEquals(CapabilityAvailability.UNAVAILABLE, row.availability)
        assertTrue(row.reason.contains("Root", ignoreCase = true))
    }

    @Test
    fun `confirmed root enables typed process inspection but leaves unimplemented groups degraded`() {
        val states = CapabilityMatrix.derive(inputs(rootProbeAttempted = true, rootConfirmed = true))
        val inspection = state(states, BridgeCapability.PROCESS_INSPECTION)
        assertEquals(CapabilityAvailability.AVAILABLE, inspection.availability)
        assertEquals(BridgeTransport.ROOT, inspection.transport)
        val packageOperations = state(states, BridgeCapability.PRIVILEGED_PACKAGE_OPERATIONS)
        assertEquals(CapabilityAvailability.DEGRADED, packageOperations.availability)
        assertEquals(BridgeTransport.ROOT, packageOperations.transport)
        assertTrue(CapabilityMatrix.snapshot(inputs(rootProbeAttempted = true, rootConfirmed = true), 1L)
            .capabilities.contains(BridgeCapability.PROCESS_INSPECTION))
    }

    @Test
    fun `ready Shizuku exposes only the typed inspection capability`() {
        val input = inputs(shizukuInstalled = true, shizukuReady = true, shizukuUid = 2000)
        val states = CapabilityMatrix.derive(input)
        val inspection = state(states, BridgeCapability.PROCESS_INSPECTION)
        assertEquals(CapabilityAvailability.AVAILABLE, inspection.availability)
        assertEquals(BridgeTransport.SHIZUKU_ADB, inspection.transport)
        assertEquals(CapabilityAvailability.DEGRADED,
            state(states, BridgeCapability.PRIVILEGED_FILESYSTEM).availability)
        assertTrue(BridgePrivilege.SHIZUKU_ADB in CapabilityMatrix.privileges(input))
        val snapshot = CapabilityMatrix.snapshot(input, 2L)
        assertTrue(snapshot.capabilities.contains(BridgeCapability.PROCESS_INSPECTION))
        assertFalse(snapshot.capabilities.contains(BridgeCapability.PRIVILEGED_FILESYSTEM))
    }

    @Test
    fun `Shizuku root UID is represented as a separate privilege and transport`() {
        val input = inputs(shizukuInstalled = true, shizukuReady = true, shizukuUid = 0)
        val inspection = state(CapabilityMatrix.derive(input), BridgeCapability.PROCESS_INSPECTION)
        assertEquals(BridgeTransport.SHIZUKU_ROOT, inspection.transport)
        assertTrue(BridgePrivilege.SHIZUKU_ROOT in CapabilityMatrix.privileges(input))
        assertFalse(BridgePrivilege.SHIZUKU_ADB in CapabilityMatrix.privileges(input))
    }

    @Test
    fun `unimplemented subsystems never report available`() {
        val states = CapabilityMatrix.derive(
            inputs(shizukuInstalled = true, accessibilityServiceEnabled = true)
        )
        assertEquals(
            CapabilityAvailability.AVAILABLE,
            state(states, BridgeCapability.SYSTEM_SETTINGS).availability
        )
        assertEquals(
            CapabilityAvailability.PERMISSION_REQUIRED,
            state(states, BridgeCapability.SCREEN_CAPTURE).availability
        )
    }

    @Test
    fun `accessibility capabilities follow the real service state`() {
        val off = CapabilityMatrix.derive(inputs(accessibilityServiceEnabled = false))
        for (capability in listOf(BridgeCapability.ACCESSIBLE_UI_TREE, BridgeCapability.UI_GESTURES)) {
            assertEquals(CapabilityAvailability.PERMISSION_REQUIRED, state(off, capability).availability)
            assertNull(state(off, capability).transport)
        }
        val on = CapabilityMatrix.derive(inputs(accessibilityServiceEnabled = true))
        for (capability in listOf(BridgeCapability.ACCESSIBLE_UI_TREE, BridgeCapability.UI_GESTURES)) {
            assertEquals(CapabilityAvailability.AVAILABLE, state(on, capability).availability)
            assertEquals(BridgeTransport.ACCESSIBILITY, state(on, capability).transport)
        }
    }

    @Test
    fun `shizuku app presence alone grants no privilege`() {
        val privileges = CapabilityMatrix.privileges(inputs(shizukuInstalled = true))
        assertEquals(setOf(BridgePrivilege.STANDARD), privileges)
    }

    @Test
    fun `confirmed root adds direct root privilege`() {
        val privileges = CapabilityMatrix.privileges(
            inputs(rootProbeAttempted = true, rootConfirmed = true)
        )
        assertTrue(BridgePrivilege.DIRECT_ROOT in privileges)
        assertTrue(BridgePrivilege.STANDARD in privileges)
    }

    @Test
    fun `snapshot exposes only available capabilities and notes the rest`() {
        val now = System.currentTimeMillis()
        val snapshot = CapabilityMatrix.snapshot(inputs(notificationsEnabled = false), now)
        assertEquals(now, snapshot.checkedAtEpochMillis)
        assertTrue(BridgeCapability.APP_LAUNCH in snapshot.capabilities)
        assertFalse(BridgeCapability.NOTIFICATIONS in snapshot.capabilities)
        assertFalse(BridgeCapability.SCREEN_CAPTURE in snapshot.capabilities)
        assertTrue(snapshot.notes.any { it.startsWith("NOTIFICATIONS:") })
    }
}
