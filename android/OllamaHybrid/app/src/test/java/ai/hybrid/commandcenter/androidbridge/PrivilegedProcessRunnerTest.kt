package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PrivilegedProcessRunnerTest {
    private fun requirePosixShell() {
        assumeTrue(
            "These process integration tests run on Linux/macOS CI hosts",
            java.io.File("/bin/sh").canExecute()
        )
    }

    @Test
    fun drainsLargeOutputWithoutDeadlockAndCapsRetainedText() {
        requirePosixShell()
        val result = PrivilegedProcessRunner.run(
            command = listOf("/bin/sh", "-c", "head -c 131072 /dev/zero | tr '\\000' x"),
            timeoutMillis = 5_000,
            outputLimitChars = 4_096
        )
        assertTrue(!result.timedOut)
        assertEquals(0, result.exitCode)
        assertEquals(4_096, result.output.length)
        assertTrue(result.output.all { it == 'x' })
        assertEquals(null, result.readerError)
    }

    @Test
    fun timesOutAChattyProcessAndStillReturnsBoundedPartialOutput() {
        requirePosixShell()
        val result = PrivilegedProcessRunner.run(
            command = listOf("/bin/sh", "-c", "while true; do printf x; done"),
            timeoutMillis = 200,
            outputLimitChars = 1_024
        )
        assertTrue(result.timedOut)
        assertEquals(1_024, result.output.length)
    }
}
