package ai.hybrid.commandcenter.androidbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class PrivilegedProcessRunnerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun failureKeepsStdoutStderrAndExitCodeSeparate() {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val command = if (windows) listOf("cmd.exe", "/d", "/c", "(echo stdout)&(echo stderr 1>&2)&exit /b 7")
            else listOf("/bin/sh", "-c", "printf stdout; printf stderr >&2; exit 7")
        val result = PrivilegedProcessRunner.run(command, 5_000, Int.MAX_VALUE, closeInput = true, separateErrorStream = true)
        assertEquals(7, result.exitCode)
        assertEquals("stdout", result.stdout.trim())
        assertEquals("stderr", result.stderr.trim())
        assertTrue(!result.timedOut)
    }

    private fun requirePosixShell() {
        assumeTrue(
            "These process integration tests run on Linux/macOS CI hosts",
            java.io.File("/bin/sh").canExecute()
        )
    }

    @Test fun failedWorkingDirectoryStopsTheWholeScript() {
        requirePosixShell()
        val directory = temporary.newFolder()
        val script = ShellCommandTool.scriptInDirectory("printf first; touch marker.txt", directory.resolve("missing").path)
        val result = PrivilegedProcessRunner.run(listOf("/bin/sh", "-c", script), 3_000, Int.MAX_VALUE, true, directory)
        assertTrue(result.exitCode != 0)
        assertTrue(!directory.resolve("marker.txt").exists())
    }

    @Test fun timeoutIncludesDescendantPipeAndStopsDelayedSideEffects() {
        requirePosixShell()
        val directory = temporary.newFolder()
        val started = System.nanoTime()
        val result = PrivilegedProcessRunner.run(listOf("/bin/sh", "-c", "(sleep 2; touch marker.txt) &"), 150, Int.MAX_VALUE, true, directory, true)
        assertTrue(result.timedOut)
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_500)
        Thread.sleep(2_100)
        assertTrue(!directory.resolve("marker.txt").exists())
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

    @Test
    fun consoleCanSetItsWorkingDirectoryAndCloseInput() {
        val directory = temporary.newFolder()
        directory.resolve("console-fixture.txt").writeText("console ok")
        val windows = System.getProperty("os.name").startsWith("Windows")
        val command = if (windows) listOf("cmd.exe", "/d", "/c", "type console-fixture.txt")
        else listOf("/bin/sh", "-c", "cat console-fixture.txt; cat")
        val result = PrivilegedProcessRunner.run(command, 5_000, Int.MAX_VALUE, closeInput = true, directory = directory)

        assertEquals(0, result.exitCode)
        assertEquals("console ok", result.output.trim())
    }
}
