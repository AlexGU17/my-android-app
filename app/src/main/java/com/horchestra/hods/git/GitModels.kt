package com.horchestra.hods.git

/**
 * Унифицированные сущности HODS (§7.5), не зависящие от конкретной платформы.
 * "Отсутствующие на конкретной платформе возможности должны обозначаться как
 * неподдерживаемые, а не имитироваться" — поэтому результаты операций — sealed
 * classes с явным Unsupported, а не молчаливый no-op/пустой список.
 */
enum class GitPlatformType { GITHUB, GITLAB, GITEA }

/** Ссылка на репозиторий в терминах конкретной платформы (владелец + имя, либо числовой id у GitLab). */
data class GitRepositoryRef(
    val owner: String,
    val name: String,
    /** GitLab адресует проекты числовым id ИЛИ URL-encoded "owner/name" — если id известен, используем его (надёжнее для вложенных групп). */
    val platformProjectId: String? = null
)

data class GitRepository(
    val ref: GitRepositoryRef,
    val fullName: String,
    val defaultBranch: String,
    val private: Boolean,
    val htmlUrl: String,
    val cloneUrl: String
)

data class GitBranch(
    val name: String,
    val commitSha: String,
    val protected: Boolean
)

data class GitFileContent(
    val path: String,
    val content: String,
    /** blob sha (GitHub/Gitea) — нужен для последующего update через Contents API. GitLab это не требует. */
    val sha: String?
)

enum class FileChangeType { ADD, MODIFY, DELETE }

data class FileChange(
    val path: String,
    /** null только для DELETE. */
    val newContent: String?,
    val changeType: FileChangeType
)

data class CreatePullRequestRequest(
    val sourceBranch: String,
    val targetBranch: String,
    val title: String,
    val description: String
)

data class GitPullRequest(
    val number: Int,
    val url: String,
    val state: String,
    val sourceBranch: String,
    val targetBranch: String
)

/**
 * Результат операции — вместо исключений для ожидаемых/предсказуемых исходов.
 * Unsupported — платформа/версия сервера не предоставляет эту возможность
 * (§7.5), а не ошибка выполнения.
 */
sealed class GitOperationResult<out T> {
    data class Success<T>(val value: T) : GitOperationResult<T>()
    data class Unsupported(val reason: String) : GitOperationResult<Nothing>()
    data class Error(val message: String, val cause: Throwable? = null) : GitOperationResult<Nothing>()
}

data class GitConnectionTestResult(
    val success: Boolean,
    val accountName: String? = null,
    val message: String? = null
)
