package ai.hybrid.commandcenter.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelRunwayTest {
    @Test
    fun fullLapStaysInsideTheLaneAndReturnsHome() {
        val lap = (0..1000).map { pixelPose(it / 1000f) }
        assertTrue(lap.all { it.position in 0f..1f && it.pace in 0f..1f && it.jump in 0f..1f })
        assertEquals(0f, lap.first().position, 0.0001f)
        assertEquals(1f, lap[500].position, 0.0001f)
        assertEquals(lap.first().position, lap.last().position, 0.0001f)
        assertTrue(lap.take(501).zipWithNext().all { (a, b) -> a.position <= b.position })
        assertTrue(lap.drop(500).zipWithNext().all { (a, b) -> a.position >= b.position })
    }

    @Test
    fun jumpsBothWaysAndTurnsWhileStopped() {
        val lap = (0..1000).map { pixelPose(it / 1000f) }
        assertTrue(lap.any { it.direction > 0 && it.jump > 0.95f })
        assertTrue(lap.any { it.direction < 0 && it.jump > 0.95f })
        val turns = lap.zipWithNext().filter { (a, b) -> a.direction != b.direction }
        assertEquals(2, turns.size)
        assertTrue(turns.all { (a, b) -> a.pace == 0f && b.pace == 0f })
    }
}
