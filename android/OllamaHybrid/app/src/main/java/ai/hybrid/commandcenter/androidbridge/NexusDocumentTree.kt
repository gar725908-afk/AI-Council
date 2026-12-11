package ai.hybrid.commandcenter.androidbridge

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import ai.hybrid.commandcenter.nexus.MaterialTextExtractor
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Persistent Android access to the folder selected in Device Core. */
internal class NexusDocumentTree(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val preferences = appContext.getSharedPreferences("nexus_document_tree", Context.MODE_PRIVATE)

    data class Entry(
        val uri: Uri,
        val tree: Uri,
        val id: String,
        val name: String,
        val mime: String,
        val flags: Int,
        val size: Long?,
        val parent: Uri?,
        val path: String
    ) {
        val directory: Boolean get() = mime == Document.MIME_TYPE_DIR
        val format: NexusDocumentFormat? get() = NexusDocumentFormat.forName(name)
    }

    val selectedTree: Uri? get() = preferences.getString(TREE, null)?.let(Uri::parse)

    fun selectTree(tree: Uri, grantedFlags: Int) = mutations.withLock {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) {
            "Android не вернул адрес папки."
        }
        val modes = grantedFlags and URI_MODES
        require(modes and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) { "Android не выдал доступ к чтению папки." }
        val previous = selectedTree
        resolver.takePersistableUriPermission(tree, modes)
        if (!preferences.edit().putString(TREE, tree.toString()).commit()) {
            if (previous != tree) release(tree)
            throw IOException("Не удалось сохранить выбранную папку.")
        }
        if (previous != null && previous != tree) release(previous)
    }

    private fun release(tree: Uri) {
        val previous = resolver.persistedUriPermissions.firstOrNull { it.uri == tree } ?: return
        val flags = (if (previous.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (previous.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (flags != 0) {
            try {
                resolver.releasePersistableUriPermission(tree, flags)
            } catch (_: SecurityException) {
                // Android may already have revoked this grant.
            }
        }
    }

    fun resolve(path: String = ""): Entry {
        val names = pathParts(path)
        val tree = selectedTree ?: throw SecurityException("Выберите папку в разделе «Устройство → Файлы телефона».")
        val root = query(
            tree, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
            "", null
        )
        return names.fold(root) { folder, name ->
            val matches = list(folder).filter { it.name == name }
            if (matches.size != 1) {
                throw FileNotFoundException(
                    if (matches.isEmpty()) "В выбранной папке нет «$path»." else "Имя «$name» встречается несколько раз."
                )
            }
            matches.single()
        }
    }

    fun list(folder: Entry): List<Entry> {
        require(folder.directory) { "«${folder.name}» — файл." }
        val address = DocumentsContract.buildChildDocumentsUriUsingTree(folder.tree, folder.id)
        return resolver.query(address, COLUMNS, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val name = cursor.getString(1)
                    add(
                        Entry(
                            DocumentsContract.buildDocumentUriUsingTree(folder.tree, id), folder.tree, id, name,
                            cursor.getString(2), cursor.getInt(3), if (cursor.isNull(4)) null else cursor.getLong(4),
                            folder.uri, childPath(folder.path, name)
                        )
                    )
                }
            }.sortedWith(compareBy<Entry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        } ?: throw IOException("Android не вернул содержимое папки.")
    }

    private fun query(tree: Uri, resultUri: Uri, parentPath: String, parent: Uri?): Entry {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(resultUri))
        return resolver.query(uri, COLUMNS, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) throw FileNotFoundException("Файл или папка больше недоступны.")
            val name = cursor.getString(1)
            Entry(
                uri, tree, cursor.getString(0), name, cursor.getString(2), cursor.getInt(3),
                if (cursor.isNull(4)) null else cursor.getLong(4), parent, if (parent == null) "" else childPath(parentPath, name)
            )
        } ?: throw FileNotFoundException("Android не вернул файл или папку.")
    }

    fun read(entry: Entry): MaterialTextExtractor.Extraction {
        require(!entry.directory) { "Выберите файл." }
        val format = entry.format
        if (format?.editableText == true) {
            return MaterialTextExtractor.Extraction.Text(readText(entry), entry.name.substringAfterLast('.', "txt"))
        }
        if (format == null) return MaterialTextExtractor.Extraction.Unsupported(
            "Можно извлечь текст из PDF, DOCX, XLSX и обычных текстовых файлов."
        )
        return readStream(entry).use { MaterialTextExtractor.extract(entry.name, it.readBytes()) }
    }

    fun readText(entry: Entry): String {
        require(entry.format?.editableText == true && !entry.directory) { "Выберите текстовый файл." }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        return readStream(entry).use { decoder.decode(ByteBuffer.wrap(it.readBytes())).toString() }
    }

    fun replaceText(entry: Entry, previous: String, text: String) = mutations.withLock {
        requireActive(entry)
        require(entry.format?.editableText == true && !entry.directory) { "Выберите текстовый файл." }
        if (readText(entry) != previous) throw IOException("Файл изменился. Откройте свежую версию перед сохранением.")
        if (text == previous) return
        try {
            writeStream(entry.uri).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        } catch (error: IOException) {
            try {
                writeStream(entry.uri).use { it.write(previous.toByteArray(Charsets.UTF_8)) }
            } catch (restore: Exception) {
                throw IOException("Сохранение прервано. Не удалось восстановить исходный текст.", restore)
            }
            throw error
        }
    }

    fun createFolder(folder: Entry, name: String): Entry = mutations.withLock {
        requireActive(folder)
        validateName(name)
        create(folder, name, Document.MIME_TYPE_DIR)
    }

    fun createDocument(folder: Entry, name: String, text: String): Entry = mutations.withLock {
        requireActive(folder)
        validateName(name)
        val format = NexusDocumentFormat.forName(name)
            ?: throw IllegalArgumentException("Для нового файла укажите .txt, .md, .csv, .json, .log, .docx, .xlsx или .pdf.")
        val document = create(folder, name, format.mime)
        try {
            writeStream(document.uri).use { format.write(text, it) }
            document
        } catch (error: Exception) {
            rollBackCreate(document.uri, error)
            throw error
        }
    }

    fun copy(entry: Entry, folder: Entry): Entry = mutations.withLock {
        requireActive(entry, folder)
        checkDestination(entry, folder)
        copyDocument(entry, folder, hashSetOf())
    }

    private fun copyDocument(entry: Entry, folder: Entry, ancestors: MutableSet<String>): Entry {
        require(entry.id !in ancestors) { "Android вернул циклическую ссылку на папку." }
        if (entry.flags and Document.FLAG_SUPPORTS_COPY != 0) {
            val uri = DocumentsContract.copyDocument(resolver, entry.uri, folder.uri)
                ?: throw IOException("Android не создал копию.")
            try {
                return query(folder.tree, uri, folder.path, folder.uri)
            } catch (error: Exception) {
                rollBackCreate(uri, error)
                throw error
            }
        }
        val children = if (entry.directory) list(entry) else emptyList()
        val copy = create(folder, entry.name, entry.mime)
        try {
            if (entry.directory) {
                ancestors.add(entry.id)
                children.forEach { child -> copyDocument(child, copy, ancestors) }
            } else {
                readStream(entry).use { input -> writeStream(copy.uri).use { output -> input.copyTo(output) } }
            }
            return copy
        } catch (error: Exception) {
            rollBackCreate(copy.uri, error)
            throw error
        } finally {
            ancestors.remove(entry.id)
        }
    }

    fun move(path: String, destination: String): Pair<Entry, Entry> = mutations.withLock {
        val entry = resolve(path)
        entry to move(entry, resolve(destination))
    }

    fun move(entry: Entry, folder: Entry): Entry = mutations.withLock {
        requireActive(entry, folder)
        checkDestination(entry, folder)
        val source = entry.parent ?: throw IllegalArgumentException("Выберите файл или вложенную папку.")
        if (source == folder.uri) return@withLock entry
        require(list(folder).none { it.name == entry.name }) { "В папке назначения уже есть «${entry.name}»." }
        val moved = DocumentsContract.moveDocument(resolver, entry.uri, source, folder.uri)
            ?: throw IOException("Android не переместил файл или папку.")
        query(folder.tree, moved, folder.path, folder.uri)
    }

    fun rename(path: String, name: String): Pair<Entry, Entry> = mutations.withLock {
        val entry = resolve(path)
        entry to rename(entry, name)
    }

    fun rename(entry: Entry, name: String): Entry = mutations.withLock {
        requireActive(entry)
        val parent = entry.parent ?: throw IllegalArgumentException("Выберите файл или вложенную папку.")
        validateName(name)
        if (name == entry.name) return@withLock entry
        val parentPath = entry.path.substringBeforeLast('/', "")
        val parentEntry = query(entry.tree, parent, "", null).copy(path = parentPath)
        val exists = list(parentEntry).any { it.name == name && it.id != entry.id }
        require(!exists) { "В папке уже есть «$name»." }
        val renamed = DocumentsContract.renameDocument(resolver, entry.uri, name)
        if (renamed != null) return@withLock query(entry.tree, renamed, parentPath, parent)
        // Providers may keep the existing document ID and return no new URI.
        list(parentEntry).singleOrNull { it.id == entry.id && it.name == name }
            ?: throw IOException("Android не переименовал файл или папку.")
    }

    fun delete(path: String): Entry = mutations.withLock {
        val entry = resolve(path)
        delete(entry)
        entry
    }

    fun delete(entry: Entry) = mutations.withLock {
        requireActive(entry)
        require(entry.parent != null) { "Выберите файл или вложенную папку." }
        if (!DocumentsContract.deleteDocument(resolver, entry.uri)) throw IOException("Android не удалил объект.")
    }

    fun open(entry: Entry, edit: Boolean = false) {
        requireActive(entry)
        require(!entry.directory) { "Выберите файл." }
        val target = Intent(if (edit) Intent.ACTION_EDIT else Intent.ACTION_VIEW)
            .setDataAndType(entry.uri, entry.mime)
            .addFlags(if (edit) URI_MODES else Intent.FLAG_GRANT_READ_URI_PERMISSION)
        target.clipData = ClipData.newRawUri(entry.name, entry.uri)
        appContext.startActivity(
            Intent.createChooser(target, if (edit) "Редактировать документ" else "Открыть файл")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun create(folder: Entry, name: String, mime: String): Entry {
        require(folder.directory) { "Выберите папку назначения." }
        val uri = DocumentsContract.createDocument(resolver, folder.uri, mime, name)
            ?: throw IOException("Android не создал «$name».")
        try {
            return query(folder.tree, uri, folder.path, folder.uri)
        } catch (error: Exception) {
            rollBackCreate(uri, error)
            throw error
        }
    }

    private fun readStream(entry: Entry): InputStream =
        resolver.openInputStream(entry.uri) ?: throw IOException("Android не открыл «${entry.name}» для чтения.")

    private fun writeStream(uri: Uri): OutputStream =
        resolver.openOutputStream(uri, "wt") ?: throw IOException("Android не открыл файл для записи.")

    private fun requireActive(entry: Entry, other: Entry = entry) {
        require(entry.tree == selectedTree && other.tree == entry.tree) { "Папка Nexus была изменена." }
    }

    private fun checkDestination(entry: Entry, folder: Entry) {
        require(entry.parent != null) { "Выберите файл или вложенную папку." }
        require(folder.directory) { "Выберите папку назначения." }
        require(!entry.directory || (entry.id != folder.id && !folder.path.startsWith(entry.path + "/"))) {
            "Папку нельзя поместить внутрь неё самой."
        }
    }

    private fun rollBackCreate(uri: Uri, error: Exception) {
        try {
            if (!DocumentsContract.deleteDocument(resolver, uri)) {
                error.addSuppressed(IOException("Android сохранил незавершённый файл или папку."))
            }
        } catch (cleanup: Exception) {
            error.addSuppressed(cleanup)
        }
    }

    companion object {
        private const val TREE = "tree"
        private const val URI_MODES = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val mutations = ReentrantLock()
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE
        )

        fun pathParts(path: String): List<String> = if (path.isEmpty()) emptyList() else
            path.split('/').onEach(::validateName)

        fun validateName(name: String) {
            require(name.isNotBlank() && name != "." && name != ".." &&
                name.none { it == '/' || it == '\\' || it.isISOControl() }) {
                "Укажите имя или путь внутри выбранной папки, без «.» и «..»."
            }
        }

        private fun childPath(path: String, name: String) = if (path.isEmpty()) name else "$path/$name"
    }
}
