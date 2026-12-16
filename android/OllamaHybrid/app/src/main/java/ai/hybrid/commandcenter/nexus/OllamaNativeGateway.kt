package ai.hybrid.commandcenter.nexus

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native Ollama LAN node API per handoff section 10.3: /api/chat with
 * streaming JSONL and /api/tags for actual model discovery. The native API is
 * preferred over the OpenAI-compatible shim; a /v1 suffix in a stored
 * endpoint is stripped so older configurations keep working.
 */
object OllamaApi {

    data class ChatChunk(val content: String?, val done: Boolean, val error: String?, val reason: String = "")

    /** Base LAN URL without a trailing /v1 (legacy configs) or trailing slash. */
    fun baseUrl(endpoint: String): String {
        val base = ProviderEndpointPolicy.base(endpoint)
        val trimmedPath = base.encodedPath.trimEnd('/').removeSuffix("/v1")
        val builder = base.newBuilder().encodedPath(if (trimmedPath.isEmpty()) "/" else "$trimmedPath/")
        return builder.build().toString().trimEnd('/')
    }

    fun chatUrl(endpoint: String): String = baseUrl(endpoint) + "/api/chat"

    fun tagsUrl(endpoint: String): String = baseUrl(endpoint) + "/api/tags"

    internal fun chatPayload(request: CompletionRequest): JSONObject {
        val options = JSONObject().put("num_predict", -1)
        if (request.contextTokens > 0) options.put("num_ctx", request.contextTokens)
        return JSONObject()
            .put("model", request.model)
            .put("stream", true)
            .put("options", options)
            .put("messages", JSONArray().apply {
                request.messages.forEach { message ->
                    put(JSONObject().put("role", message.role).put("content", message.content))
                }
            })
    }

    /**
     * One NDJSON line of a streaming /api/chat response. Unparseable lines
     * return null so a partial buffer never crashes the stream.
     */
    fun parseChatLine(line: String): ChatChunk? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        val json = try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            return null
        }
        val error = json.optString("error").takeIf { it.isNotBlank() }
        val content = json.optJSONObject("message")?.optString("content")?.takeIf { it.isNotEmpty() }
        return ChatChunk(content = content, done = json.optBoolean("done", false), error = error, reason = json.optString("done_reason"))
    }

    /** Model names from a /api/tags payload, bounded and order-preserving. */
    fun parseTags(jsonText: String, maxModels: Int = 200): List<String> {
        val models = JSONObject(jsonText).optJSONArray("models") ?: return emptyList()
        return buildList {
            for (index in 0 until models.length()) {
                if (size >= maxModels) break
                val name = models.optJSONObject(index)?.optString("name")?.trim()
                if (!name.isNullOrEmpty() && name.length <= 256) add(name)
            }
        }
    }
}

class OllamaNativeGateway(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
) : ModelGateway {

    override fun stream(request: CompletionRequest): Flow<String> = flow {
        require(request.model.isNotBlank()) { "Не указана модель." }
        val payload = OllamaApi.chatPayload(request)
        val httpRequest = Request.Builder()
            .url(OllamaApi.chatUrl(request.endpoint))
            .header("Accept", "application/x-ndjson")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(httpRequest).execute().use { response ->
            if (!response.isSuccessful) {
                val body = response.body?.string().orEmpty()
                throw ProviderHttpException(response.code, body)
            }
            val source = response.body?.source()
                ?: throw IOException("Ollama вернул пустой ответ.")
            while (true) {
                val line = source.readUtf8Line() ?: throw IOException("Ollama прервал поток ответа.")
                if (line.isBlank()) continue
                val chunk = OllamaApi.parseChatLine(line) ?: throw IOException("Повреждён фрагмент ответа Ollama.")
                chunk.error?.let { throw IOException("Ollama: ${it}") }
                chunk.content?.let { emit(it) }
                if (chunk.reason == "length") throw IOException("Ollama остановил генерацию по длине.")
                if (chunk.done) break
            }
        }
    }
        // The blocking HTTP call must never run on the collector's thread: the chat
        // collects on the main thread, where Android throws NetworkOnMainThreadException.
        .streamOnIo()
}

// A failing flowOn producer can cancel the consumer before it drains queued
// tokens. Send the terminal error in order, then rethrow on the receiving side.
internal fun Flow<String>.streamOnIo(): Flow<String> =
    map { Result.success(it) }
        .catch { emit(Result.failure(it)) }
        .flowOn(Dispatchers.IO)
        .map { it.getOrThrow() }
