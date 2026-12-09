package ai.hybrid.commandcenter.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class ResourceGovernorTest {

    private fun verdict(
        workload: ResourceGovernor.Workload = ResourceGovernor.Workload.LOCAL_INFERENCE,
        battery: Int? = 80,
        charging: Boolean? = false,
        thermal: Int? = 0,
        ram: Long? = 2_000_000_000L
    ) = ResourceGovernor.evaluate(workload, battery, charging, thermal, ram)

    @Test
    fun everyWorkloadIsAllowedRegardlessOfDeviceTelemetry() {
        for (workload in ResourceGovernor.Workload.values()) {
            assertEquals(
                ResourceGovernor.Verdict.Allow,
                verdict(
                    workload = workload,
                    battery = 1,
                    charging = false,
                    thermal = 6,
                    ram = 1L
                )
            )
        }
    }

    @Test
    fun missingTelemetryDoesNotBlockAnyWorkload() {
        for (workload in ResourceGovernor.Workload.values()) {
            assertEquals(
                ResourceGovernor.Verdict.Allow,
                verdict(
                    workload = workload,
                    battery = null,
                    charging = null,
                    thermal = null,
                    ram = null
                )
            )
        }
    }
}
