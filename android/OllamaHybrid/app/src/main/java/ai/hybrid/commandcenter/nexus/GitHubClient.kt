package ai.hybrid.commandcenter.nexus

import android.util.Base64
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
 * Minimal GitHub REST client so the on-device Council can do what a human
 * engineer does: read the failing source, propose a patch, open a pull
 * request.
 *
 * Repository and credentials come from the owner's settings. GitHub evaluates
 * server-side repository and branch permissions; API failures are returned to
 * the caller. Path validation here checks only empty/control-character input.
 */
data class GitHubRepo(val owner: String, val name: String, val defaultBranch: String = "main") {
    val slug: String get() = "$owner/$name"
}

data class GitHubFile(val path: String, val content: String, val sha: String)

data class GitHubPullRequest(val number: Int, val url: String, val branch: String)

object GitHubPaths {
    fun isSafe(path: String): Boolean =
        path.isNotBlank() && path.none { it.code < 0x20 || it.code == 0x7f }

    fun proposalBranch(seed: String, nowMillis: Long): String {
        val slug = seed.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "fix" }
        return "nexus/auto-fix/" + slug + "-" + nowMillis
    }

    val PROTECTED_BRANCHES = setOf("main", "master", "release", "production")

    fun isProtected(branch: String): Boolean = branch.trim().lowercase() in PROTECTED_BRANCHES
}

class GitHubClient(
    private val token: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build(),
    private val apiBase: String = "https://api.github.com"
) {
    private val json = "application/json; charset=utf-8".toMediaType()

    suspend fun resolveRepository(input: String): GitHubRepo = withContext(Dispatchers.IO) {
        val slug = input.trim().removePrefix("https://github.com/").removePrefix("github.com/").trimEnd('/').removeSuffix(".git")
        require(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+").matches(slug) && slug.substringAfter('/') !in setOf(".", "..")) {
            "Укажите ссылку на репозиторий или имя владельца и проекта через /."
        }
        val response = JSONObject(get("/repos/$slug"))
        GitHubRepo(response.getJSONObject("owner").getString("login"), response.getString("name"),
            response.getString("default_branch"))
    }

    suspend fun readFile(repo: GitHubRepo, path: String, ref: String = repo.defaultBranch): Result<GitHubFile> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(GitHubPaths.isSafe(path)) { "Недопустимый путь в репозитории: " + path }
                val body = get("/repos/${repo.slug}/contents/$path?ref=$ref")
                val parsed = JSONObject(body)
                val encoded = parsed.optString("content").replace("\n", "")
                val decoded = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
                GitHubFile(path, decoded, parsed.optString("sha"))
            }
        }

    suspend fun listDirectory(repo: GitHubRepo, path: String, ref: String = repo.defaultBranch): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(path.isEmpty() || GitHubPaths.isSafe(path)) { "Недопустимый путь." }
                val body = get("/repos/${repo.slug}/contents/$path?ref=$ref")
                val array = JSONArray(body)
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.let { it.optString("type") + " " + it.optString("path") }
                }
            }
        }

    /**
     * Creates a branch, commits the new file content and opens a pull request.
     * Branch creation and write authorization are decided by GitHub.
     */
    suspend fun proposeFix(
        repo: GitHubRepo,
        path: String,
        newContent: String,
        baseSha: String,
        title: String,
        body: String,
        branch: String
    ): Result<GitHubPullRequest> = withContext(Dispatchers.IO) {
        runCatching {
            require(GitHubPaths.isSafe(path)) { "Недопустимый путь в репозитории." }
            require(newContent.isNotBlank()) { "Пустое содержимое файла — изменение отклонено." }

            val baseRef = JSONObject(get("/repos/${repo.slug}/git/ref/heads/${repo.defaultBranch}"))
            val baseCommitSha = baseRef.getJSONObject("object").getString("sha")

            post(
                "/repos/${repo.slug}/git/refs",
                JSONObject().put("ref", "refs/heads/$branch").put("sha", baseCommitSha)
            )

            put(
                "/repos/${repo.slug}/contents/$path",
                JSONObject()
                    .put("message", title)
                    .put("content", Base64.encodeToString(newContent.toByteArray(), Base64.NO_WRAP))
                    .put("sha", baseSha)
                    .put("branch", branch)
            )

            val pr = JSONObject(
                post(
                    "/repos/${repo.slug}/pulls",
                    JSONObject()
                        .put("title", title)
                        .put("body", body)
                        .put("head", branch)
                        .put("base", repo.defaultBranch)
                )
            )
            GitHubPullRequest(pr.optInt("number"), pr.optString("html_url"), branch)
        }
    }

    private fun get(path: String): String = execute(requestBuilder(path).get().build())

    private fun post(path: String, payload: JSONObject): String =
        execute(requestBuilder(path).post(payload.toString().toRequestBody(json)).build())

    private fun put(path: String, payload: JSONObject): String =
        execute(requestBuilder(path).put(payload.toString().toRequestBody(json)).build())

    private fun requestBuilder(path: String): Request.Builder = Request.Builder()
        .url(apiBase + path)
        .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "NEXUS-Android")

    private fun execute(request: Request): String =
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
                throw IOException("GitHub вернул HTTP ${response.code}" + if (message.isBlank()) "." else ": $message")
            }
            body
        }

    private companion object {}
}
