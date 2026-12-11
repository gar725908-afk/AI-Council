package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File

/** Local device queries that run the platform's commands in the Nexus console directory. */
internal class AndroidShellQueryTool(private val context: Context) : AndroidBridgeTool {
    override val id = ID
    override val capability = BridgeCapability.DEVICE_DIAGNOSTICS
    override val risk = ActionRisk.READ_ONLY
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = "Запускает офлайн-команду Android в рабочей папке консоли Nexus: " +
        "pwd показывает путь, ls — файлы консоли, id — пользователя процесса, df — свободное место. " +
        "Для файлов в папке, выбранной владельцем в Nexus, используй documents.*."
    override val agentInputSchema = """{"type":"object","properties":{"command":{"type":"string","enum":["pwd","ls","id","df"]}},"required":["command"],"additionalProperties":false}"""

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        val command = arguments["command"]
        return if (arguments.size == 1 && command != null && command in QUERIES) null
        else "Укажите одну команду: pwd, ls, id или df."
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult {
        val error = validateAgentArguments(request.arguments)
        if (error != null) return BridgeResult(false, transport, error, errorCode = "E_ARGUMENT")
        val command = request.arguments.getValue("command")
        return try {
            val result = runInterruptible(Dispatchers.IO) {
                PrivilegedProcessRunner.run(
                    command = QUERIES.getValue(command),
                    timeoutMillis = 0,
                    outputLimitChars = Int.MAX_VALUE,
                    closeInput = true,
                    directory = consoleDirectory(context)
                )
            }
            val message = buildString {
                appendLine("$command · код выхода ${result.exitCode ?: "неизвестен"}")
                result.readerError?.let { appendLine(it) }
                append(result.output.trimEnd())
            }.trimEnd()
            val success = result.exitCode == 0 && result.readerError == null
            BridgeResult(success, transport, message, errorCode = if (success) null else "E_SHELL")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            BridgeResult(false, transport, error.message ?: "Android не запустил команду.", errorCode = "E_SHELL")
        }
    }

    companion object {
        const val ID = "shell.query"
        // All executable names and operands are chosen by Nexus, including the fixed df target.
        private val QUERIES = mapOf(
            "pwd" to listOf("/system/bin/pwd"),
            "ls" to listOf("/system/bin/ls", "-1", "."),
            "id" to listOf("/system/bin/id"),
            "df" to listOf("/system/bin/df", "-h", ".")
        )
    }
}

internal fun consoleDirectory(context: Context): File = File(context.filesDir, "console").apply {
    if (!isDirectory) mkdirs()
    check(isDirectory) { "Не удалось открыть рабочую папку консоли." }
}
