package com.horchestra.hods.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.CertificatePinner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class HodsAgentConnection(
    val baseUrl: String,
    val bearerToken: String,
    /** Base64 SHA-256 certificate pin without the "sha256/" prefix. */
    val certificatePin: String
)

data class HodsAgentExecutionRequest(
    val executionId: String = UUID.randomUUID().toString(),
    val taskId: String,
    val projectId: String,
    val operationId: String,
    val agentId: String,
    val action: String,
    val workspaceRef: String,
    val parameters: JSONObject,
    val timeoutSeconds: Int,
    val policySnapshot: JSONObject
)

data class HodsAgentExecutionResult(
    val executionId: String,
    val operationId: String,
    val finalState: String,
    val startedAt: String,
    val finishedAt: String,
    val exitCode: Int?,
    val summary: String,
    val metrics: JSONObject
)

/**
 * HTTPS-only transport for the external Astra Linux Agent.
 * The caller supplies credentials from the platform's protected secret store.
 * A certificate pin is mandatory; the default trust chain is never bypassed.
 */
@Singleton
class HodsAgentClient @Inject constructor(
    private val baseClient: OkHttpClient
) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(
        connection: HodsAgentConnection,
        request: HodsAgentExecutionRequest
    ): HodsAgentExecutionResult = withContext(Dispatchers.IO) {
        require(connection.bearerToken.isNotBlank()) { "HODS Agent credential is missing" }
        require(connection.certificatePin.isNotBlank()) { "HODS Agent TLS pin is required" }
        val base = connection.baseUrl.trimEnd('/')
        val uri = java.net.URI(base)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "HODS Agent URL must use HTTPS"
        }
        val client = baseClient.newBuilder()
            .certificatePinner(
                CertificatePinner.Builder()
                    .add(uri.host, "sha256/${connection.certificatePin}")
                    .build()
            )
            .callTimeout((request.timeoutSeconds + 30L).coerceAtMost(86430L), TimeUnit.SECONDS)
            .build()

        val payload = JSONObject()
            .put("schema_version", 1)
            .put("execution_id", request.executionId)
            .put("task_id", request.taskId)
            .put("project_id", request.projectId)
            .put("operation_id", request.operationId)
            .put("agent_id", request.agentId)
            .put("action", request.action)
            .put("workspace_ref", request.workspaceRef)
            .put("parameters", request.parameters)
            .put("timeout_seconds", request.timeoutSeconds)
            .put("policy_snapshot", request.policySnapshot)

        call(client, connection, "$base/api/v1/executions", "POST", payload)
        val deadline = System.currentTimeMillis() + (request.timeoutSeconds + 30L) * 1000L
        while (System.currentTimeMillis() < deadline) {
            val status = call(client, connection, "$base/api/v1/executions/${request.executionId}", "GET")
            val state = status.optString("state")
            if (state in TERMINAL_STATES) {
                val result = call(
                    client, connection,
                    "$base/api/v1/executions/${request.executionId}/result", "GET"
                )
                require(result.optString("operation_id") == request.operationId) {
                    "HODS Agent returned a mismatched operation_id"
                }
                return@withContext HodsAgentExecutionResult(
                    executionId = request.executionId,
                    operationId = result.getString("operation_id"),
                    finalState = result.getString("final_state"),
                    startedAt = result.getString("started_at"),
                    finishedAt = result.getString("finished_at"),
                    exitCode = if (result.isNull("exit_code")) null else result.optInt("exit_code"),
                    summary = result.optString("result_summary").take(2048),
                    metrics = result.optJSONObject("metrics") ?: JSONObject()
                )
            }
            delay(1500)
        }
        throw IllegalStateException("HODS Agent execution polling timed out")
    }

    private fun call(
        client: OkHttpClient,
        connection: HodsAgentConnection,
        url: String,
        method: String,
        body: JSONObject? = null
    ): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${connection.bearerToken}")
            .header("Accept", "application/json")
        if (method == "POST") {
            builder.post((body ?: JSONObject()).toString().toRequestBody(jsonType))
        } else {
            builder.get()
        }
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("HODS Agent HTTP ${response.code}: ${text.take(512)}")
            }
            return JSONObject(text)
        }
    }

    private companion object {
        val TERMINAL_STATES = setOf("SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT", "REJECTED", "RECOVERY_REQUIRED")
    }
}
