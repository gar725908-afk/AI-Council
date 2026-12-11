package ai.hybrid.commandcenter.androidbridge

import android.content.Context
import ai.hybrid.commandcenter.nexus.MaterialTextExtractor
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Typed Android document actions for the on-device model. */
internal class NexusDocumentTool private constructor(
    private val tree: NexusDocumentTree,
    private val action: Action
) : AndroidBridgeTool {
    override val id = "documents.${action.id}"
    override val capability = BridgeCapability.USER_SELECTED_FILES
    override val risk = action.risk
    override val supportedTransports = setOf(BridgeTransport.NATIVE)
    override val agentDescription = action.description
    override val agentInputSchema: String = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject().apply {
            (action.required + action.optional).forEach { put(it, JSONObject().put("type", "string")) }
        })
        .put("required", JSONArray(action.required.toList()))
        .put("additionalProperties", false)
        .toString()

    override fun validateAgentArguments(arguments: Map<String, String>): String? {
        return try {
            require(arguments.keys.containsAll(action.required) && arguments.keys.all { it in action.required || it in action.optional }) {
                "Аргументы $id: обязательные ${action.required.joinToString()}, по выбору ${action.optional.joinToString()}."
            }
            arguments["path"]?.let {
                require(action == Action.LIST || it.isNotBlank()) { "Укажите путь к файлу или вложенной папке." }
                NexusDocumentTree.pathParts(it)
                if (action == Action.DELETE) {
                    require(it.none { character -> character == '*' || character == '?' }) {
                        "Укажите точное имя удаляемого файла или папки."
                    }
                }
            }
            arguments["folder"]?.let(NexusDocumentTree::pathParts)
            arguments["name"]?.let(NexusDocumentTree::validateName)
            null
        } catch (error: IllegalArgumentException) {
            error.message ?: "Проверьте аргументы документа."
        }
    }

    override suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult = try {
        val arguments = request.arguments
        val validation = validateAgentArguments(arguments)
        if (validation != null) {
            BridgeResult(false, transport, validation, errorCode = "E_ARGUMENT")
        } else withContext(Dispatchers.IO) {
            when (action) {
                Action.LIST -> {
                    val folder = tree.resolve(arguments["path"].orEmpty())
                    val entries = tree.list(folder).map { entry ->
                        JSONObject().put("name", entry.name).put("path", entry.path)
                            .put("directory", entry.directory).put("mime", entry.mime)
                            .apply { entry.size?.let { put("size", it) } }
                    }
                    BridgeResult(
                        true, transport, "Папка прочитана. Объектов: ${entries.size}.",
                        mapOf("path" to folder.path, "entries" to JSONArray(entries).toString())
                    )
                }
                Action.READ -> {
                    val file = tree.resolve(arguments.getValue("path"))
                    when (val extraction = tree.read(file)) {
                        is MaterialTextExtractor.Extraction.Text -> BridgeResult(
                            true, transport, "Текст извлечён из «${file.name}».",
                            mapOf("path" to file.path, "text" to extraction.text, "format" to extraction.format)
                        )
                        is MaterialTextExtractor.Extraction.Unsupported ->
                            BridgeResult(false, transport, extraction.reason, errorCode = "E_FORMAT")
                    }
                }
                Action.OPEN -> {
                    val file = tree.resolve(arguments.getValue("path"))
                    // APK installation starts only from the file manager and the Android installer.
                    require(!file.name.endsWith(".apk", ignoreCase = true) && file.mime != APK_MIME) {
                        "Чтобы открыть APK, нажмите на файл в разделе «Файлы телефона»."
                    }
                    withContext(Dispatchers.Main) { tree.open(file) }
                    BridgeResult(true, transport, "Открыт системный выбор приложения.", mapOf("path" to file.path))
                }
                Action.CREATE_FOLDER -> {
                    val folder = tree.resolve(arguments["folder"].orEmpty())
                    val created = tree.createFolder(folder, arguments.getValue("name"))
                    BridgeResult(true, transport, "Папка создана.", mapOf("path" to created.path))
                }
                Action.CREATE_FILE -> {
                    val folder = tree.resolve(arguments["folder"].orEmpty())
                    val created = tree.createDocument(folder, arguments.getValue("name"), arguments["text"].orEmpty())
                    BridgeResult(true, transport, "Файл создан.", mapOf("path" to created.path))
                }
                Action.COPY -> {
                    val source = tree.resolve(arguments.getValue("path"))
                    val destination = tree.resolve(arguments.getValue("folder"))
                    val copy = tree.copy(source, destination)
                    BridgeResult(true, transport, "Копия создана.", mapOf("path" to copy.path))
                }
                Action.REPLACE_TEXT -> {
                    val file = tree.resolve(arguments.getValue("path"))
                    tree.replaceText(file, arguments.getValue("previous"), arguments.getValue("text"))
                    BridgeResult(true, transport, "Текст сохранён.", mapOf("path" to file.path))
                }
                Action.RENAME -> {
                    val (entry, renamed) = tree.rename(arguments.getValue("path"), arguments.getValue("name"))
                    val message = if (entry.path == renamed.path) "Имя «${entry.name}» уже задано."
                    else "«${entry.path}» переименован в «${renamed.path}»."
                    BridgeResult(true, transport, message,
                        mapOf("path" to renamed.path, "previous_path" to entry.path))
                }
                Action.MOVE -> {
                    val (entry, moved) = tree.move(arguments.getValue("path"), arguments.getValue("folder"))
                    val message = if (entry.path == moved.path) "«${entry.path}» уже находится в указанной папке."
                    else "«${entry.path}» перемещён в «${moved.path}»."
                    BridgeResult(true, transport, message, mapOf("path" to moved.path, "previous_path" to entry.path))
                }
                Action.DELETE -> {
                    val entry = tree.delete(arguments.getValue("path"))
                    BridgeResult(true, transport, "«${entry.path}» удалён.", mapOf("path" to entry.path))
                }
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        val code = when (error) {
            is SecurityException -> "E_PERMISSION"
            is FileNotFoundException -> "E_PATH_NOT_FOUND"
            is IllegalArgumentException -> "E_ARGUMENT"
            else -> "E_DOCUMENT"
        }
        BridgeResult(false, transport, error.message ?: "Android не выполнил действие с документом.", errorCode = code)
    }

    private enum class Action(
        val id: String,
        val description: String,
        val required: Set<String> = emptySet(),
        val optional: Set<String> = emptySet(),
        val risk: ActionRisk = ActionRisk.READ_ONLY
    ) {
        LIST("list", "Показывает содержимое выбранной в Nexus папки. Пустой path открывает её корень.", optional = setOf("path")),
        READ("read", "Извлекает текст PDF, DOCX, XLSX, TXT, MD, JSON, LOG или CSV по path из documents.list.", setOf("path")),
        OPEN("open", "Открывает документ из documents.list через системный выбор приложения.", setOf("path"), risk = ActionRisk.REVERSIBLE),
        CREATE_FOLDER("create_folder", "Создаёт папку с именем name. folder — путь из documents.list, пустой означает корень.",
            setOf("name"), setOf("folder"), ActionRisk.REVERSIBLE),
        CREATE_FILE("create_file",
            "Создаёт новый TXT, MD, JSON, LOG, CSV, DOCX, XLSX или PDF. folder — папка назначения, name содержит расширение, text — содержимое. Для XLSX строки разделяются переводом строки, столбцы — табуляцией.",
            setOf("name"), setOf("folder", "text"), ActionRisk.REVERSIBLE),
        COPY("copy", "Создаёт копию файла или папки по path в folder из documents.list. Пустой folder означает корень.",
            setOf("path", "folder"), risk = ActionRisk.REVERSIBLE),
        REPLACE_TEXT("replace_text",
            "Редактирует TXT, MD, JSON, LOG или CSV в выбранной папке. Передайте path, исходный текст previous из documents.read и новый текст text.",
            setOf("path", "previous", "text"), risk = ActionRisk.REVERSIBLE),
        RENAME("rename",
            "По просьбе владельца переименовывает файл или вложенную папку. path — точный путь из documents.list, name — новое имя без пути.",
            setOf("path", "name"), risk = ActionRisk.REVERSIBLE),
        MOVE("move",
            "По просьбе владельца перемещает файл или папку внутри выбранной папки. path — точный исходный путь, folder — существующая папка назначения, пустой folder означает корень.",
            setOf("path", "folder"), risk = ActionRisk.REVERSIBLE),
        DELETE("delete",
            "Удаляет явно указанный владельцем файл или вложенную папку целиком. path — один точный путь из documents.list. Уточни, если названо несколько одноимённых объектов.",
            setOf("path"), risk = ActionRisk.DESTRUCTIVE)
    }

    companion object {
        internal const val APK_MIME = "application/vnd.android.package-archive"
        fun tools(context: Context): List<AndroidBridgeTool> {
            val tree = NexusDocumentTree(context)
            return Action.entries.map { NexusDocumentTool(tree, it) }
        }
    }
}
