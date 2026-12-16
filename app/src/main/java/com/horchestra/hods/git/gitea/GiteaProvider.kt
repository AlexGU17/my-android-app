package com.horchestra.hods.git.gitea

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
import java.util.Base64
import java.util.UUID

/**
 * GiteaProvider (§7.4): Gitea API v1 — Self-Hosted или совместимые размещения
 * (адрес сервера из connection.serverUrl, например "https://gitea.example.com/api/v1").
 *
 * Авторизация — токен доступа через заголовок "Authorization: token <token>".
 *
 * ЧЕСТНОЕ ОГРАНИЧЕНИЕ (§7.5: "отсутствующие возможности... обозначаются как
 * неподдерживаемые, а не имитируются"): в отличие от GitHub (Git Data API) и
 * GitLab (Commits API с actions), Gitea не предоставляет во всех
 * распространённых версиях единый атомарный эндпоинт для коммита НЕСКОЛЬКИХ
 * файлов. Поэтому commitChanges здесь — ПОСЛЕДОВАТЕЛЬНОСТЬ вызовов Contents
 * API (по одному файлу за раз, каждый — свой коммит). Если часть файлов
 * применится, а на каком-то последующем вызов упадёт — ветка останется в
 * ЧАСТИЧНО применённом состоянии. Это сознательно НЕ скрыто за красивым
 * единым результатом: метод возвращает Error с указанием, на каком файле
 * остановились, если дошёл не до конца.
 */
class GiteaProvider(
    private val httpClient: OkHttpClient,
    private val securityManager: SecurityManager,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String
) : GitProvider {

    override val platformType = GitPlatformType.GITEA

    override suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult {
        return try {
            val response = get(connection, "/user") ?: return GitConnectionTestResult(false, message = "Нет ответа от Gitea")
            val login = response.jsonObject["login"]?.jsonPrimitive?.contentOrNull
            GitConnectionTestResult(success = true, accountName = login)
        } catch (e: Exception) {
            log(connection.connectionId, ErrorCode.NETWORK_ERROR, e.message)
            GitConnectionTestResult(success = false, message = "Не удалось подключиться к Gitea")
        }
    }

    override suspend fun listRepositories(connection: GitConnectionConfig): GitOperationResult<List<GitRepository>> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/user/repos?limit=50") ?: return@safeCall emptyList()
            body.jsonArray.map { it.jsonObject.toGitRepository() }
        }

    override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef): GitOperationResult<GitRepository> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/repos/${ref.owner}/${ref.name}") ?: throw IOException("Репозиторий не найден")
            body.jsonObject.toGitRepository()
        }

    override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef): GitOperationResult<List<GitBranch>> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/repos/${repo.owner}/${repo.name}/branches?limit=50") ?: return@safeCall emptyList()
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
        val body = get(connection, "/repos/${repo.owner}/${repo.name}/contents/$path?ref=$ref")
            ?: throw IOException("Файл не найден")
        val o = body.jsonObject
        val encoding = o["encoding"]?.jsonPrimitive?.contentOrNull ?: "base64"
        val rawContent = o["content"]!!.jsonPrimitive.content.replace("\n", "")
        val decoded = if (encoding == "base64") {
            String(Base64.getDecoder().decode(rawContent), Charsets.UTF_8)
        } else {
            rawContent
        }
        GitFileContent(path = path, content = decoded, sha = o["sha"]!!.jsonPrimitive.content)
    }

    override suspend fun createBranch(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        newBranchName: String,
        fromRef: String
    ): GitOperationResult<GitBranch> = safeCall(connection.connectionId) {
        val body = buildJsonObject {
            put("new_branch_name", newBranchName)
            put("old_ref_name", fromRef)
        }
        val response = post(connection, "/repos/${repo.owner}/${repo.name}/branches", body)
            ?: throw IOException("Не удалось создать ветку")
        val o = response.jsonObject
        GitBranch(
            name = o["name"]!!.jsonPrimitive.content,
            commitSha = o["commit"]!!.jsonObject["id"]!!.jsonPrimitive.content,
            protected = o["protected"]?.jsonPrimitive?.booleanOrNull ?: false
        )
    }

    /** См. KDoc класса — НЕ атомарно, по одному файлу за раз через Contents API. */
    override suspend fun commitChanges(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        changes: List<FileChange>,
        commitMessage: String
    ): GitOperationResult<String> = safeCall(connection.connectionId) {
        if (changes.isEmpty()) throw IllegalArgumentException("Пустой список изменений")

        var lastCommitSha: String? = null
        for ((index, change) in changes.withIndex()) {
            try {
                lastCommitSha = applyOneFileChange(connection, repo, branch, change, commitMessage)
            } catch (e: Exception) {
                throw IOException(
                    "Частично применено: ${index} из ${changes.size} файлов успешно, " +
                        "остановлено на '${change.path}' (${e.message}). Ветка '$branch' в промежуточном состоянии.",
                    e
                )
            }
        }
        lastCommitSha ?: throw IOException("Ни один файл не был применён")
    }

    private suspend fun applyOneFileChange(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        change: FileChange,
        commitMessage: String
    ): String {
        val basePath = "/repos/${repo.owner}/${repo.name}/contents/${change.path}"
        return when (change.changeType) {
            FileChangeType.ADD -> {
                val body = buildJsonObject {
                    put("content", Base64.getEncoder().encodeToString((change.newContent ?: "").toByteArray(Charsets.UTF_8)))
                    put("branch", branch)
                    put("message", commitMessage)
                }
                val response = post(connection, basePath, body) ?: throw IOException("Create file failed")
                response.jsonObject["commit"]!!.jsonObject["sha"]!!.jsonPrimitive.content
            }
            FileChangeType.MODIFY -> {
                val existing = get(connection, "$basePath?ref=$branch")
                    ?: throw IOException("Не удалось получить текущий sha файла для обновления")
                val existingSha = existing.jsonObject["sha"]!!.jsonPrimitive.content
                val body = buildJsonObject {
                    put("content", Base64.getEncoder().encodeToString((change.newContent ?: "").toByteArray(Charsets.UTF_8)))
                    put("sha", existingSha)
                    put("branch", branch)
                    put("message", commitMessage)
                }
                val response = put(connection, basePath, body) ?: throw IOException("Update file failed")
                response.jsonObject["commit"]!!.jsonObject["sha"]!!.jsonPrimitive.content
            }
            FileChangeType.DELETE -> {
                val existing = get(connection, "$basePath?ref=$branch")
                    ?: throw IOException("Не удалось получить текущий sha файла для удаления")
                val existingSha = existing.jsonObject["sha"]!!.jsonPrimitive.content
                val body = buildJsonObject {
                    put("sha", existingSha)
                    put("branch", branch)
                    put("message", commitMessage)
                }
                val response = delete(connection, basePath, body) ?: throw IOException("Delete file failed")
                response.jsonObject["commit"]!!.jsonObject["sha"]!!.jsonPrimitive.content
            }
        }
    }

    override suspend fun createPullRequest(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest> = safeCall(connection.connectionId) {
        val body = buildJsonObject {
            put("head", request.sourceBranch)
            put("base", request.targetBranch)
            put("title", request.title)
            put("body", request.description)
        }
        val response = post(connection, "/repos/${repo.owner}/${repo.name}/pulls", body)
            ?: throw IOException("Не удалось создать Pull Request")
        val o = response.jsonObject
        GitPullRequest(
            number = o["number"]!!.jsonPrimitive.int,
            url = o["html_url"]!!.jsonPrimitive.content,
            state = o["state"]!!.jsonPrimitive.content,
            sourceBranch = request.sourceBranch,
            targetBranch = request.targetBranch
        )
    }

    // --- вспомогательное ---

    private fun JsonObject.toGitRepository(): GitRepository {
        val fullName = this["full_name"]!!.jsonPrimitive.content
        val parts = fullName.split("/", limit = 2)
        return GitRepository(
            ref = GitRepositoryRef(owner = parts.getOrElse(0) { "" }, name = parts.getOrElse(1) { fullName }),
            fullName = fullName,
            defaultBranch = this["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main",
            private = this["private"]?.jsonPrimitive?.booleanOrNull ?: false,
            htmlUrl = this["html_url"]!!.jsonPrimitive.content,
            cloneUrl = this["clone_url"]!!.jsonPrimitive.content
        )
    }

    private inline fun <T> safeCall(connectionId: String, block: () -> T): GitOperationResult<T> =
        try {
            GitOperationResult.Success(block())
        } catch (e: IOException) {
            log(connectionId, ErrorCode.NETWORK_ERROR, e.message)
            GitOperationResult.Error(e.message ?: "Сетевая ошибка при обращении к Gitea", e)
        } catch (e: Exception) {
            log(connectionId, ErrorCode.UNKNOWN_ERROR, e.message)
            GitOperationResult.Error(e.message ?: "Неизвестная ошибка Gitea API", e)
        }

    private suspend fun get(connection: GitConnectionConfig, path: String): JsonElement? =
        execute(connection, "GET", path, null)

    private suspend fun post(connection: GitConnectionConfig, path: String, body: JsonObject?): JsonElement? =
        execute(connection, "POST", path, body)

    private suspend fun put(connection: GitConnectionConfig, path: String, body: JsonObject?): JsonElement? =
        execute(connection, "PUT", path, body)

    private suspend fun delete(connection: GitConnectionConfig, path: String, body: JsonObject?): JsonElement? =
        execute(connection, "DELETE", path, body)

    private suspend fun execute(connection: GitConnectionConfig, method: String, path: String, body: JsonObject?): JsonElement? {
        val token = tokenProvider(connection)
        val url = connection.serverUrl.trimEnd('/') + path
        val builder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "token $token")

        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            "PUT" -> builder.put((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            "DELETE" -> builder.delete((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            else -> error("Неподдерживаемый HTTP-метод: $method")
        }

        httpClient.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Gitea API ${response.code} на $path: ${raw.take(300)}")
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
                component = "GiteaProvider",
                requestId = connectionId,
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
