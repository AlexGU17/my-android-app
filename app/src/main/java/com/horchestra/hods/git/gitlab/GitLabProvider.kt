package com.horchestra.hods.git.gitlab

import com.horchestra.hods.git.*
import com.horchestra.hods.security.HodsSecrets
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.LogEntry
import com.horchestra.security.SecurityManager
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID

/**
 * GitLabProvider (§7.3): GitLab REST API v4 — и GitLab.com, и Self-Managed
 * (адрес сервера берётся из connection.serverUrl, обычно "https://gitlab.example.com/api/v4").
 *
 * Авторизация — личный токен доступа через заголовок PRIVATE-TOKEN (простой
 * и самый распространённый способ для PAT; полноценный OAuth2-флоу с
 * редиректом в браузер — отдельная задача UI, не часть этого прохода).
 *
 * commitChanges здесь ПРОЩЕ и честно АТОМАРНЕЕ, чем у GitHub: GitLab
 * предоставляет единый эндпоинт Commits API с массивом actions — не нужен
 * весь Git Data API (blobs/trees/commits/refs), один POST-запрос.
 */
class GitLabProvider(
    private val httpClient: OkHttpClient,
    private val securityManager: SecurityManager,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String
) : GitProvider {

    override val platformType = GitPlatformType.GITLAB

    override suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult {
        return try {
            val response = get(connection, "/user") ?: return GitConnectionTestResult(false, message = "Нет ответа от GitLab")
            val username = response.jsonObject["username"]?.jsonPrimitive?.contentOrNull
            GitConnectionTestResult(success = true, accountName = username)
        } catch (e: Exception) {
            log(connection.connectionId, ErrorCode.NETWORK_ERROR, e.message)
            GitConnectionTestResult(success = false, message = "Не удалось подключиться к GitLab")
        }
    }

    override suspend fun listRepositories(connection: GitConnectionConfig): GitOperationResult<List<GitRepository>> =
        safeCall(connection.connectionId) {
            // membership=true — только проекты, в которых пользователь состоит; первая страница (100).
            // Пагинация по заголовку X-Next-Page — не реализована в этом проходе, как и у GitHub.
            val body = get(connection, "/projects?membership=true&per_page=100") ?: return@safeCall emptyList()
            body.jsonArray.map { it.jsonObject.toGitRepository() }
        }

    override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef): GitOperationResult<GitRepository> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/projects/${projectId(ref)}") ?: throw IOException("Проект не найден")
            body.jsonObject.toGitRepository()
        }

    override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef): GitOperationResult<List<GitBranch>> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/projects/${projectId(repo)}/repository/branches?per_page=100") ?: return@safeCall emptyList()
            body.jsonArray.map { el ->
                val o = el.jsonObject
                GitBranch(
                    name = o["name"]!!.jsonPrimitive.content,
                    commitSha = o["commit"]!!.jsonObject["id"]!!.jsonPrimitive.content,
                    protected = o["protected"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }
        }

    override suspend fun getFileContent(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        path: String,
        ref: String
    ): GitOperationResult<GitFileContent> = safeCall(connection.connectionId) {
        val encodedPath = URLEncoder.encode(path, "UTF-8").replace("+", "%20")
        val body = get(connection, "/projects/${projectId(repo)}/repository/files/$encodedPath?ref=$ref")
            ?: throw IOException("Файл не найден")
        val o = body.jsonObject
        val encoding = o["encoding"]?.jsonPrimitive?.contentOrNull ?: "base64"
        val rawContent = o["content"]!!.jsonPrimitive.content.replace("\n", "")
        val decoded = if (encoding == "base64") {
            String(java.util.Base64.getDecoder().decode(rawContent), Charsets.UTF_8)
        } else {
            rawContent
        }
        GitFileContent(path = path, content = decoded, sha = o["blob_id"]?.jsonPrimitive?.contentOrNull)
    }

    override suspend fun createBranch(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        newBranchName: String,
        fromRef: String
    ): GitOperationResult<GitBranch> = safeCall(connection.connectionId) {
        val body = post(
            connection,
            "/projects/${projectId(repo)}/repository/branches?branch=${URLEncoder.encode(newBranchName, "UTF-8")}&ref=${URLEncoder.encode(fromRef, "UTF-8")}",
            null
        ) ?: throw IOException("Не удалось создать ветку")
        val o = body.jsonObject
        GitBranch(
            name = o["name"]!!.jsonPrimitive.content,
            commitSha = o["commit"]!!.jsonObject["id"]!!.jsonPrimitive.content,
            protected = o["protected"]?.jsonPrimitive?.booleanOrNull ?: false
        )
    }

    /**
     * GitLab Commits API: один POST с массивом actions — атомарно на стороне
     * сервера, без ручной сборки blob/tree/commit, в отличие от GitHub (§7.5:
     * платформенные различия — это нормально, лишь бы итоговая гарантия
     * атомарности была честной, а не имитированной).
     */
    override suspend fun commitChanges(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        changes: List<FileChange>,
        commitMessage: String
    ): GitOperationResult<String> = safeCall(connection.connectionId) {
        if (changes.isEmpty()) throw IllegalArgumentException("Пустой список изменений")

        val actions = buildJsonArray {
            for (change in changes) {
                addJsonObject {
                    put("action", when (change.changeType) {
                        FileChangeType.ADD -> "create"
                        FileChangeType.MODIFY -> "update"
                        FileChangeType.DELETE -> "delete"
                    })
                    put("file_path", change.path)
                    if (change.changeType != FileChangeType.DELETE) {
                        put("content", change.newContent ?: "")
                    }
                }
            }
        }
        val body = buildJsonObject {
            put("branch", branch)
            put("commit_message", commitMessage)
            put("actions", actions)
        }
        val response = post(connection, "/projects/${projectId(repo)}/repository/commits", body)
            ?: throw IOException("Не удалось создать коммит")
        response.jsonObject["id"]!!.jsonPrimitive.content
    }

    override suspend fun createPullRequest(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest> = safeCall(connection.connectionId) {
        // В терминологии GitLab это Merge Request, но наружу — тот же унифицированный GitPullRequest (§7.5).
        val body = buildJsonObject {
            put("source_branch", request.sourceBranch)
            put("target_branch", request.targetBranch)
            put("title", request.title)
            put("description", request.description)
        }
        val response = post(connection, "/projects/${projectId(repo)}/merge_requests", body)
            ?: throw IOException("Не удалось создать Merge Request")
        val o = response.jsonObject
        GitPullRequest(
            number = o["iid"]!!.jsonPrimitive.int,
            url = o["web_url"]!!.jsonPrimitive.content,
            state = o["state"]!!.jsonPrimitive.content,
            sourceBranch = request.sourceBranch,
            targetBranch = request.targetBranch
        )
    }

    // --- вспомогательное ---

    /** GitLab адресует проект либо числовым id, либо URL-encoded "owner/name" (надёжнее — platformProjectId, если известен). */
    private fun projectId(ref: GitRepositoryRef): String =
        ref.platformProjectId ?: URLEncoder.encode("${ref.owner}/${ref.name}", "UTF-8")

    private fun JsonObject.toGitRepository(): GitRepository {
        val pathWithNamespace = this["path_with_namespace"]!!.jsonPrimitive.content
        val parts = pathWithNamespace.split("/")
        return GitRepository(
            ref = GitRepositoryRef(
                owner = parts.dropLast(1).joinToString("/"),
                name = parts.last(),
                platformProjectId = this["id"]!!.jsonPrimitive.content
            ),
            fullName = pathWithNamespace,
            defaultBranch = this["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main",
            private = this["visibility"]?.jsonPrimitive?.contentOrNull != "public",
            htmlUrl = this["web_url"]!!.jsonPrimitive.content,
            cloneUrl = this["http_url_to_repo"]!!.jsonPrimitive.content
        )
    }

    private inline fun <T> safeCall(connectionId: String, block: () -> T): GitOperationResult<T> =
        try {
            GitOperationResult.Success(block())
        } catch (e: IOException) {
            log(connectionId, ErrorCode.NETWORK_ERROR, e.message)
            GitOperationResult.Error("Сетевая ошибка при обращении к GitLab", e)
        } catch (e: Exception) {
            log(connectionId, ErrorCode.UNKNOWN_ERROR, e.message)
            GitOperationResult.Error(e.message ?: "Неизвестная ошибка GitLab API", e)
        }

    private suspend fun get(connection: GitConnectionConfig, path: String): JsonElement? =
        execute(connection, "GET", path, null)

    private suspend fun post(connection: GitConnectionConfig, path: String, body: JsonObject?): JsonElement? =
        execute(connection, "POST", path, body)

    private suspend fun execute(connection: GitConnectionConfig, method: String, path: String, body: JsonObject?): JsonElement? {
        val token = tokenProvider(connection)
        val url = connection.serverUrl.trimEnd('/') + path
        val builder = Request.Builder()
            .url(url)
            .addHeader("PRIVATE-TOKEN", token)

        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            else -> error("Неподдерживаемый HTTP-метод: $method")
        }

        httpClient.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("GitLab API ${response.code} на $path: ${raw.take(300)}")
            }
            if (raw.isBlank()) return null
            return Json.parseToJsonElement(raw)
        }
    }

    private suspend fun tokenProvider(connection: GitConnectionConfig): String =
        securityManager.getSecret(connection.credentialSecretId)
            ?: throw HodsSecrets.SecretNotConfiguredException(connection.credentialSecretId)

    private fun log(connectionId: String, code: ErrorCode, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.WARNING,
                errorCode = code,
                component = "GitLabProvider",
                requestId = connectionId,
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
