package ai.hybrid.commandcenter.androidbridge

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs a fixed, host-owned process command while draining stdout/stderr concurrently.
 *
 * Waiting for exit before reading the pipe can deadlock when a command writes more
 * than the OS pipe buffer. The reader always drains to EOF, but retains only the
 * configured output prefix so a noisy command cannot grow memory without bound.
 */
object PrivilegedProcessRunner {
    data class Result(
        val exitCode: Int?,
        val output: String,
        val timedOut: Boolean,
        val readerError: String? = null
    )

    fun run(
        command: List<String>,
        timeoutMillis: Long,
        outputLimitChars: Int
    ): Result {
        require(command.isNotEmpty() && command.all { it.isNotBlank() })
        require(timeoutMillis > 0L)
        require(outputLimitChars >= 0)

        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder(minOf(outputLimitChars, 8_192))
        val readerFailure = AtomicReference<Throwable?>(null)
        val drained = CountDownLatch(1)

        val readerThread = Thread({
            try {
                process.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(4_096)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        synchronized(output) {
                            val remaining = outputLimitChars - output.length
                            if (remaining > 0) output.append(buffer, 0, minOf(count, remaining))
                        }
                    }
                }
            } catch (error: Throwable) {
                readerFailure.set(error)
            } finally {
                drained.countDown()
            }
        }, "nexus-privileged-output").apply {
            isDaemon = true
            start()
        }

        val finished = try {
            process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            throw error
        }

        if (!finished) {
            process.destroy()
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                runCatching { process.waitFor(1, TimeUnit.SECONDS) }
            }
        }

        val readerFinished = drained.await(READER_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!readerFinished) {
            runCatching { process.inputStream.close() }
            readerThread.interrupt()
            readerThread.join(READER_JOIN_TIMEOUT_MS)
        }

        val captured = synchronized(output) { output.toString() }
        val error = readerFailure.get()?.let { it.message ?: it.javaClass.simpleName }
        return Result(
            exitCode = if (finished) process.exitValue() else null,
            output = captured,
            timedOut = !finished,
            readerError = when {
                !readerFinished -> "Поток вывода не завершился после остановки процесса."
                error is String && error.isNotBlank() -> error
                else -> null
            }
        )
    }

    private const val READER_JOIN_TIMEOUT_MS = 2_000L
}
