package com.horchestra.hods.git.github

import com.horchestra.hods.git.*
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.logging.LogEntry
import com.horchestra.security.SecurityManager
import kotlinx.serialization.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.UUID

/**
 * GitHubProvider (§7.2): реальные вызовы GitHub REST API v3 (api.github.com).
 *
 * Авторизация в этой реализации — Personal Access Token / fine-grained token
 * через заголовок "Authorization: Bearer <token>" (classic PAT или
 * fine-grained PAT оба подходят). GitHub App (предпочтительный механизм по
 * §7.2 — "минимальные разрешения") здесь НЕ реализован: это отдельная задача
 * (JWT, подписанный приватным ключом приложения RS256, обмен на installation
 * access token) — честно не делаю вид, что она есть, см. README. Интерфейс
 * [GitProvider] не завязан на способ авторизации — PAT можно заменить на App
 * позже без изменения контракта.
 *
 * commitChanges реализован через полный Git Data API (blobs → tree → commit →
 * update ref) — это единственный способ атомарно закоммитить НЕСКОЛЬКО файлов
 * за одну операцию; Contents API (PUT /contents/{path}) работает только с
 * одним файлом за раз и был бы НЕ атомарен для multi-file ChangeSet.
 */
class GitHubProvider(
    private val httpClient: OkHttpClient,
    /** Один экземпляр обслуживает МНОГО подключений (разные токены/аккаунты,
     * возможно GitHub Enterprise с другим serverUrl) — поэтому токен
     * резолвится по connection.credentialSecretId на каждый вызов, а не
     * фиксируется один раз в конструкторе (в отличие от LLM-провайдеров,
     * где один экземпляр = один аккаунт). */
    private val securityManager: SecurityManager,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String
) : GitProvider {

    override val platformType = GitPlatformType.GITHUB

    override suspend fun testConnection(connection: GitConnectionConfig): GitConnectionTestResult {
        return try {
            val response = get(connection, "/user")
            if (response == null) return GitConnectionTestResult(false, message = "Нет ответа от GitHub")
            val login = response.jsonObject["login"]?.jsonPrimitive?.contentOrNull
            GitConnectionTestResult(success = true, accountName = login)
        } catch (e: Exception) {
            log(connection.connectionId, ErrorCode.NETWORK_ERROR, e.message)
            GitConnectionTestResult(success = false, message = "Не удалось подключиться к GitHub")
        }
    }

    override suspend fun listRepositories(connection: GitConnectionConfig): GitOperationResult<List<GitRepository>> =
        safeCall(connection.connectionId) {
            // per_page=100 — первая страница. Пагинация по Link-заголовку — не
            // реализована в этом проходе (§7.2 честно: список будет неполным
            // для аккаунтов с >100 репозиториями), см. README.
            val body = get(connection, "/user/repos?per_page=100&sort=updated") ?: return@safeCall emptyList()
            body.jsonArray.map { it.jsonObject.toGitRepository() }
        }

    override suspend fun getRepository(connection: GitConnectionConfig, ref: GitRepositoryRef): GitOperationResult<GitRepository> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/repos/${ref.owner}/${ref.name}")
                ?: throw IOException("Репозиторий не найден")
            body.jsonObject.toGitRepository()
        }

    override suspend fun listBranches(connection: GitConnectionConfig, repo: GitRepositoryRef): GitOperationResult<List<GitBranch>> =
        safeCall(connection.connectionId) {
            val body = get(connection, "/repos/${repo.owner}/${repo.name}/branches?per_page=100") ?: return@safeCall emptyList()
            body.jsonArray.map { el ->
                val o = el.jsonObject
                GitBranch(
                    name = o["name"]!!.jsonPrimitive.content,
                    commitSha = o["commit"]!!.jsonObject["sha"]!!.jsonPrimitive.content,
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
        val baseSha = resolveRefSha(connection, repo, fromRef)
            ?: throw IOException("Не удалось определить SHA исходной ветки/тега '$fromRef'")

        val requestBody = buildJsonObject {
            put("ref", "refs/heads/$newBranchName")
            put("sha", baseSha)
        }
        post(connection, "/repos/${repo.owner}/${repo.name}/git/refs", requestBody)
        GitBranch(name = newBranchName, commitSha = baseSha, protected = false)
    }

    /**
     * Полный Git Data API: getRef → getCommit → createBlob×N → createTree →
     * createCommit → updateRef (fast-forward, НЕ force — §6.9: принудительный
     * push запрещён по умолчанию).
     */
    override suspend fun commitChanges(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        branch: String,
        changes: List<FileChange>,
        commitMessage: String
    ): GitOperationResult<String> = safeCall(connection.connectionId) {
        if (changes.isEmpty()) throw IllegalArgumentException("Пустой список изменений")

        val refPath = "/repos/${repo.owner}/${repo.name}/git/refs/heads/$branch"
        val refBody = get(connection, refPath) ?: throw IOException("Ветка '$branch' не найдена")
        val baseCommitSha = refBody.jsonObject["object"]!!.jsonObject["sha"]!!.jsonPrimitive.content

        val baseCommitBody = get(connection, "/repos/${repo.owner}/${repo.name}/git/commits/$baseCommitSha")
            ?: throw IOException("Не удалось получить базовый коммит")
        val baseTreeSha = baseCommitBody.jsonObject["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content

        val treeEntries = buildJsonArray {
            for (change in changes) {
                when (change.changeType) {
                    FileChangeType.DELETE -> addJsonObject {
                        put("path", change.path)
                        put("mode", "100644")
                        put("type", "blob")
                        put("sha", JsonNull) // null sha в дереве -> удаление пути (Git Data API)
                    }
                    FileChangeType.ADD, FileChangeType.MODIFY -> {
                        val blobBody = buildJsonObject {
                            put("content", change.newContent ?: "")
                            put("encoding", "utf-8")
                        }
                        val blobResponse = post(connection, "/repos/${repo.owner}/${repo.name}/git/blobs", blobBody)
                            ?: throw IOException("Не удалось создать blob для ${change.path}")
                        val blobSha = blobResponse.jsonObject["sha"]!!.jsonPrimitive.content
                        addJsonObject {
                            put("path", change.path)
                            put("mode", "100644")
                            put("type", "blob")
                            put("sha", blobSha)
                        }
                    }
                }
            }
        }

        val newTreeBody = buildJsonObject {
            put("base_tree", baseTreeSha)
            put("tree", treeEntries)
        }
        val newTreeResponse = post(connection, "/repos/${repo.owner}/${repo.name}/git/trees", newTreeBody)
            ?: throw IOException("Не удалось создать дерево")
        val newTreeSha = newTreeResponse.jsonObject["sha"]!!.jsonPrimitive.content

        val newCommitBody = buildJsonObject {
            put("message", commitMessage)
            put("tree", newTreeSha)
            putJsonArray("parents") { add(baseCommitSha) }
        }
        val newCommitResponse = post(connection, "/repos/${repo.owner}/${repo.name}/git/commits", newCommitBody)
            ?: throw IOException("Не удалось создать коммит")
        val newCommitSha = newCommitResponse.jsonObject["sha"]!!.jsonPrimitive.content

        // fast-forward update: force=false — принудительный push запрещён по умолчанию (§6.9).
        val updateRefBody = buildJsonObject {
            put("sha", newCommitSha)
            put("force", false)
        }
        patch(connection, refPath, updateRefBody)

        newCommitSha
    }

    override suspend fun createPullRequest(
        connection: GitConnectionConfig,
        repo: GitRepositoryRef,
        request: CreatePullRequestRequest
    ): GitOperationResult<GitPullRequest> = safeCall(connection.connectionId) {
        val body = buildJsonObject {
            put("title", request.title)
            put("head", request.sourceBranch)
            put("base", request.targetBranch)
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

    private suspend fun resolveRefSha(connection: GitConnectionConfig, repo: GitRepositoryRef, ref: String): String? {
        val branchRef = get(connection, "/repos/${repo.owner}/${repo.name}/git/refs/heads/$ref")
        branchRef?.jsonObject?.get("object")?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull?.let { return it }
        // ref может быть тегом или уже SHA коммита — пробуем как коммит напрямую.
        val commit = get(connection, "/repos/${repo.owner}/${repo.name}/commits/$ref")
        return commit?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull
    }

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
            GitOperationResult.Error("Сетевая ошибка при обращении к GitHub", e)
        } catch (e: Exception) {
            log(connectionId, ErrorCode.UNKNOWN_ERROR, e.message)
            GitOperationResult.Error(e.message ?: "Неизвестная ошибка GitHub API", e)
        }

    private suspend fun get(connection: GitConnectionConfig, path: String): JsonElement? =
        execute(connection, "GET", path, null)

    private suspend fun post(connection: GitConnectionConfig, path: String, body: JsonObject): JsonElement? =
        execute(connection, "POST", path, body)

    private suspend fun patch(connection: GitConnectionConfig, path: String, body: JsonObject): JsonElement? =
        execute(connection, "PATCH", path, body)

    private suspend fun execute(connection: GitConnectionConfig, method: String, path: String, body: JsonObject?): JsonElement? {
        val token = tokenProvider(connection)
        val url = connection.serverUrl.trimEnd('/') + path
        val builder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Accept", "application/vnd.github+json")
            .addHeader("X-GitHub-Api-Version", "2022-11-28")

        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            "PATCH" -> builder.patch((body?.toString() ?: "{}").toRequestBody("application/json".toMediaType()))
            else -> error("Неподдерживаемый HTTP-метод: $method")
        }

        // OkHttp execute() is blocking. Run the complete network exchange on IO,
        // never on Android's main thread (otherwise NetworkOnMainThreadException).
        return withContext(Dispatchers.IO) {
            httpClient.newCall(builder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("GitHub API ${response.code} на $path: ${raw.take(300)}")
                }
                if (raw.isBlank()) null else Json.parseToJsonElement(raw)
            }
        }
    }

    private suspend fun tokenProvider(connection: GitConnectionConfig): String =
        securityManager.getSecret(connection.credentialSecretId)
            ?: throw com.horchestra.hods.security.HodsSecrets.SecretNotConfiguredException(connection.credentialSecretId)

    private fun log(connectionId: String, code: ErrorCode, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = LogLevel.WARNING,
                errorCode = code,
                component = "GitHubProvider",
                requestId = connectionId,
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}
