package ai.hybrid.commandcenter.nexus

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Model Context Protocol client over Streamable HTTP (JSON-RPC 2.0), the
 * open standard that lets any connector expose typed tools (handoff 6.5, 8).
 * Remote tools never run directly: they are wrapped as bridge tools and go
 * through the shared Gateway without a separate NEXUS approval layer.
 */
data class McpServer(val name: String, val url: String, val bearerToken: String? = null)

data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: String,
    val readOnlyHint: Boolean
)

data class McpCallResult(val text: String, val isError: Boolean)

object McpProtocol {
    const val PROTOCOL_VERSION = "2025-03-26"

    fun request(id: Int, method: String, params: JSONObject? = null): String = JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id)
        .put("method", method)
        .apply { if (params != null) put("params", params) }
        .toString()

    fun notification(method: String): String = JSONObject()
        .put("jsonrpc", "2.0")
        .put("method", method)
        .toString()

    fun initializeParams(): JSONObject = JSONObject()
        .put("protocolVersion", PROTOCOL_VERSION)
        .put("capabilities", JSONObject())
        .put("clientInfo", JSONObject().put("name", "NEXUS").put("version", "1"))

    /** Streamable HTTP may answer with JSON or an SSE stream; return the message matching [id]. */
    fun parseResponse(body: String, contentType: String?, id: Int): JSONObject? {
        val candidates: List<String> = if (contentType?.contains("text/event-stream") == true) {
            sseDataPayloads(body)
        } else {
            listOf(body)
        }
        for (candidate in candidates) {
            val json = runCatching { JSONObject(candidate) }.getOrNull() ?: continue
            if (json.optInt("id", Int.MIN_VALUE) == id) return json
        }
        return null
    }

    fun sseDataPayloads(stream: String): List<String> = buildList {
        val current = StringBuilder()
        stream.lineSequence().forEach { line ->
            when {
                line.startsWith("data:") -> current.append(line.removePrefix("data:").trim())
                line.isBlank() && current.isNotEmpty() -> { add(current.toString()); current.clear() }
            }
        }
        if (current.isNotEmpty()) add(current.toString())
    }

    fun parseTools(response: JSONObject): List<McpTool> {
        val tools = response.optJSONObject("result")?.optJSONArray("tools") ?: return emptyList()
        return buildList {
            for (index in 0 until tools.length()) {
                val tool = tools.optJSONObject(index) ?: continue
                val name = tool.optString("name").trim()
                if (name.isEmpty()) continue
                add(
                    McpTool(
                        name = name,
                        description = tool.optString("description"),
                        inputSchema = (tool.optJSONObject("inputSchema") ?: JSONObject()).toString(),
                        readOnlyHint = tool.optJSONObject("annotations")?.optBoolean("readOnlyHint", false) == true
                    )
                )
            }
        }
    }

    fun parseCallResult(response: JSONObject): McpCallResult {
        response.optJSONObject("error")?.let { error ->
            return McpCallResult("Ошибка сервера MCP: " + error.optString("message", "unknown"), true)
        }
        val result = response.optJSONObject("result") ?: return McpCallResult("Пустой результат.", true)
        val content: JSONArray = result.optJSONArray("content") ?: JSONArray()
        val text = buildString {
            for (index in 0 until content.length()) {
                val item = content.optJSONObject(index) ?: continue
                when (item.optString("type")) {
                    "text" -> appendLine(item.optString("text"))
                    else -> appendLine("[" + item.optString("type", "content") + "]")
                }
            }
        }.trim()
        return McpCallResult(text.ifBlank { "(без текстового содержимого)" }, result.optBoolean("isError", false))
    }

    fun errorMessage(response: JSONObject): String? =
        response.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
}

class McpClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build(),
    private val authorize: ((McpServer, Boolean) -> String?)? = null
) {
    private val json = "application/json; charset=utf-8".toMediaType()

    suspend fun listTools(server: McpServer): Result<List<McpTool>> = withContext(Dispatchers.IO) {
        runCatching {
            val session = Session(server)
            session.initialize()
            val tools = mutableListOf<McpTool>()
            val seen = mutableSetOf<String>()
            var cursor = ""
            do {
                val params = JSONObject()
                if (cursor.isNotEmpty()) params.put("cursor", cursor)
                val response = session.call(3 + seen.size, "tools/list", params)
                McpProtocol.errorMessage(response)?.let { throw IOException("tools/list: $it") }
                tools.addAll(McpProtocol.parseTools(response))
                cursor = response.optJSONObject("result")?.opt("nextCursor") as? String ?: ""
                if (cursor.isNotEmpty() && !seen.add(cursor)) throw IOException("Повтор страницы инструментов MCP.")
            } while (cursor.isNotEmpty())
            tools
        }
    }

    suspend fun callTool(server: McpServer, name: String, arguments: JSONObject): Result<McpCallResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val session = Session(server)
                session.initialize()
                val response = session.call(
                    4, "tools/call", JSONObject().put("name", name).put("arguments", arguments)
                )
                McpProtocol.parseCallResult(response)
            }
        }

    private inner class Session(private val server: McpServer) {
        private var sessionId: String? = null
        private var protocol: String? = null
        private var bearer = authorize?.invoke(server, false) ?: server.bearerToken

        fun initialize() {
            val response = call(1, "initialize", McpProtocol.initializeParams())
            McpProtocol.errorMessage(response)?.let { throw IOException("initialize: $it") }
            protocol = response.optJSONObject("result")?.optString("protocolVersion")
                ?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) } ?: McpProtocol.PROTOCOL_VERSION
            post(McpProtocol.notification("notifications/initialized"), expectBody = false)
        }

        fun call(id: Int, method: String, params: JSONObject): JSONObject {
            val payload = McpProtocol.request(id, method, params)
            val (body, contentType) = try {
                post(payload, true, id)
            } catch (error: Unauthorized) {
                // Retry only the handshake, never replay a tool call.
                if (method != "initialize" || authorize == null || bearer == null) throw error
                bearer = authorize.invoke(server, true) ?: throw error
                sessionId = null
                post(payload, true, id)
            }
            return McpProtocol.parseResponse(body, contentType, id)
                ?: throw IOException("Сервер MCP не вернул ответ на $method.")
        }

        private fun post(payload: String, expectBody: Boolean, id: Int = 0): Pair<String, String?> {
            val builder = Request.Builder()
                .url(server.url)
                .header("Accept", "application/json, text/event-stream")
                .post(payload.toRequestBody(json))
            sessionId?.let { builder.header("Mcp-Session-Id", it) }
            protocol?.let { builder.header("MCP-Protocol-Version", it) }
            bearer?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }
            client.newCall(builder.build()).execute().use { response ->
                response.header("Mcp-Session-Id")?.let { sessionId = it }
                if (response.code == 401) throw Unauthorized()
                if (!response.isSuccessful && !(response.code == 202 && !expectBody)) {
                    throw IOException("Сервер MCP вернул HTTP ${response.code}.")
                }
                if (!expectBody) return "" to null
                if (response.header("Content-Type").orEmpty().contains("text/event-stream", true)) {
                    // Providers may keep SSE open indefinitely after the requested event.
                    val source = response.body?.source() ?: throw IOException("Пустой ответ MCP.")
                    val event = StringBuilder()
                    while (true) {
                        val line = source.readUtf8Line()
                        if (line.isNullOrBlank()) {
                            val parsed = McpProtocol.parseResponse(event.toString(), "text/event-stream", id)
                            if (parsed != null) return parsed.toString() to "application/json"
                            if (line == null) throw IOException("Поток MCP завершился без ответа.")
                            event.clear()
                        } else if (line.startsWith("data:")) event.appendLine(line)
                    }
                }
                val text = response.body?.string().orEmpty()
                return text to response.header("Content-Type")
            }
        }
    }

    private class Unauthorized : IOException("Сервис MCP вернул HTTP 401. Подключите аккаунт заново.")
}
