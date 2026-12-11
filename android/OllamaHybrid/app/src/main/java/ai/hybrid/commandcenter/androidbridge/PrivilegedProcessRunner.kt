package ai.hybrid.commandcenter.androidbridge

import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Drains both pipes and owns a process session when the platform provides setsid. */
object PrivilegedProcessRunner {
    data class Result(
        val exitCode: Int?, val output: String, val timedOut: Boolean,
        val readerError: String? = null, val stdout: String = output, val stderr: String = ""
    )

    fun run(
        command: List<String>, timeoutMillis: Long, outputLimitChars: Int,
        closeInput: Boolean = false, directory: File? = null,
        separateErrorStream: Boolean = false
    ): Result {
        require(command.isNotEmpty() && command.first().isNotBlank())
        require(timeoutMillis >= 0L && outputLimitChars >= 0)
        val shell = listOf("/system/bin/sh", "/bin/sh").map(::File).firstOrNull { it.canExecute() }
        val setsid = listOf("/system/bin/setsid", "/usr/bin/setsid", "/bin/setsid").map(::File).firstOrNull { it.canExecute() }
        val marker = "__NEXUS_PG_${UUID.randomUUID()}__="
        val grouped = shell != null && setsid != null
        val launch = if (grouped) listOf(setsid!!.path, shell!!.path, "-c",
            "printf '%s%s\\n' '$marker' \"\$\$\"; exec \"\$@\"", "nexus-process") + command else command
        val process = ProcessBuilder(launch).redirectErrorStream(!separateErrorStream).directory(directory).start()
        if (closeInput) try { process.outputStream.close() } catch (error: Exception) { process.destroyForcibly(); throw error }
        val startedAtNanos = System.nanoTime()
        fun remainingMillis(): Long = (timeoutMillis - (System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(0L)
        val stdout = StringBuilder(minOf(outputLimitChars, 8192))
        val stderr = StringBuilder()
        val group = AtomicInteger()
        val groupKnown = CountDownLatch(if (grouped) 1 else 0)
        val failure = AtomicReference<Throwable?>(null)
        val drained = CountDownLatch(if (separateErrorStream) 2 else 1)
        fun reader(stream: InputStream, output: StringBuilder, name: String, hasHeader: Boolean) = Thread({
            try {
                stream.bufferedReader(Charsets.UTF_8).use { input ->
                    if (hasHeader) {
                        val header = input.readLine().orEmpty()
                        if (header.startsWith(marker)) group.set(header.removePrefix(marker).toIntOrNull() ?: 0)
                        else synchronized(output) { output.append((header + "\n").take(outputLimitChars)) }
                        groupKnown.countDown()
                    }
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) {
                            val remaining = outputLimitChars - output.length
                            if (remaining > 0) output.append(buffer, 0, minOf(count, remaining))
                        }
                    }
                }
            } catch (error: Exception) {
                failure.compareAndSet(null, error)
            } finally { if (hasHeader) groupKnown.countDown(); drained.countDown() }
        }, name).apply { isDaemon = true; start() }
        val readers = mutableListOf(reader(process.inputStream, stdout, "nexus-shell-stdout", grouped))
        if (separateErrorStream) readers += reader(process.errorStream, stderr, "nexus-shell-stderr", false)
        fun stop() {
            groupKnown.await(250, TimeUnit.MILLISECONDS)
            val pid = group.get()
            if (pid > 1) runCatching {
                // The group belongs to this invocation; never signal the app's own process group.
                val killer = ProcessBuilder("kill", "-KILL", "--", "-$pid").start()
                killer.outputStream.close()
                if (!killer.waitFor(2, TimeUnit.SECONDS)) killer.destroyForcibly()
                killer.inputStream.close()
                killer.errorStream.close()
            }
            process.destroyForcibly()
            process.waitFor(1, TimeUnit.SECONDS)
            drained.await(1, TimeUnit.SECONDS)
            readers.forEach { it.interrupt() }
        }
        val finished = try {
            val exited = if (timeoutMillis > 0) process.waitFor(remainingMillis(), TimeUnit.MILLISECONDS)
                else { process.waitFor(); true }
            val outputFinished = if (!exited) false else if (timeoutMillis > 0)
                drained.await(remainingMillis(), TimeUnit.MILLISECONDS) else { drained.await(); true }
            if (!exited || !outputFinished) stop()
            exited && outputFinished
        } catch (cancelled: InterruptedException) {
            Thread.interrupted()
            try { stop() } finally { Thread.currentThread().interrupt() }
            throw cancelled
        }
        val out = synchronized(stdout) { stdout.toString() }
        val err = synchronized(stderr) { stderr.toString() }
        return Result(if (finished) process.exitValue() else null, out + err, !finished,
            failure.get()?.let { it.message ?: it.javaClass.simpleName }, out, err)
    }
}
