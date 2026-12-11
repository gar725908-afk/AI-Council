package ai.hybrid.commandcenter.androidbridge

import android.os.Environment
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Reads Android shared storage using the permissions already granted to Nexus. */
class SharedStorageTool(private val readText: Boolean) : AndroidBridgeTool {
    override val id = if (readText) "files.read_text" else "files.list"
    override val capability = BridgeCapability.USER_SELECTED_FILES
    override val risk = ActionRisk.READ_ONLY
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = if (readText) {
        "Читает UTF-8 файл по пути из files.list. Пример: Download/notes.txt."
    } else {
        "Перечисляет файлы и папки в общем хранилище Android. Пустой путь открывает корень, Download — загрузки."
    }
    override val agentInputSchema = if (readText) {
        """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"],"additionalProperties":false}"""
    } else {
        """{"type":"object","properties":{"path":{"type":"string"}},"additionalProperties":false}"""
    }

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        if (arguments.keys.any { it != "path" }) return "Поддерживается только аргумент path."
        if (readText && arguments["path"].isNullOrBlank()) return "Укажите путь к текстовому файлу."
        return null
    }

    @Suppress("DEPRECATION")
    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult =
        withContext(Dispatchers.IO) {
            fun failure(message: String, code: String) = BridgeResult(false, transport, message, errorCode = code)
            validateAgentArguments(request.arguments)?.let { return@withContext failure(it, "E_ARGUMENT") }
            try {
                val root = Environment.getExternalStorageDirectory().canonicalFile
                val relativePath = request.arguments["path"].orEmpty()
                val requested = File(relativePath).let { if (it.isAbsolute) it else File(root, relativePath) }
                val file = requested.canonicalFile
                if (!file.toPath().startsWith(root.toPath())) {
                    return@withContext failure("Укажите путь в общем хранилище Android.", "E_STORAGE_PATH")
                }
                val name = file.relativeTo(root).path
                if (readText) {
                    val content = Files.newBufferedReader(file.toPath(), Charsets.UTF_8).use { it.readText() }
                    BridgeResult(true, transport, "Текст файла прочитан.", mapOf("path" to name, "text" to content))
                } else {
                    val children = Files.newDirectoryStream(file.toPath()).use { directory ->
                        directory.map { it.toFile() }.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name })
                    }
                    val entries = JSONArray()
                    for (child in children) {
                        entries.put(JSONObject().put("path", child.relativeTo(root).path).put("directory", child.isDirectory))
                    }
                    BridgeResult(true, transport, "Объектов: ${children.size}.", mapOf("path" to name, "entries" to entries.toString()))
                }
            } catch (_: SecurityException) {
                failure("Android отклонил доступ к общему хранилищу.", "E_PERMISSION")
            } catch (_: AccessDeniedException) {
                failure("Android отклонил доступ к общему хранилищу.", "E_PERMISSION")
            } catch (_: NoSuchFileException) {
                failure("Путь не найден.", "E_PATH_NOT_FOUND")
            } catch (_: DirectoryIteratorException) {
                failure("Не удалось прочитать содержимое папки.", "E_DIRECTORY_ACCESS")
            } catch (_: IOException) {
                if (readText) failure("Не удалось прочитать путь или декодировать файл как UTF-8.", "E_FILE_READ")
                else failure("Не удалось прочитать содержимое папки.", "E_DIRECTORY_ACCESS")
            }
        }
}
