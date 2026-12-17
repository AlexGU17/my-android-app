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
import com.horchestra.security.SecurityManager
import com.horchestra.hods.security.HodsSecrets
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
    val traceId: String,
    val parentOperationId: String?,
    val conversationId: String?,
    val requestId: String?,
    val agentId: String,
    val action: String,
    val workspaceRef: String,
    val parameters: JSONObject,
    val timeoutSeconds: Int,
    val policySnapshot: JSONObject
)

data class HodsAgentPairingResult(val agentId: String, val runtimeId: String, val platform: String, val connection: HodsAgentConnection, val capabilities: List<String>)

data class HodsAgentExecutionResult(
    val executionId: String,
    val operationId: String,
    val traceId: String,
    val finalState: String,
    val startedAt: String,
    val finishedAt: String,
    val exitCode: Int?,
    val summary: String,
    val metrics: JSONObject,
    val parentOperationId: String? = null,
    val conversationId: String? = null,
    val requestId: String? = null
)

/**
 * HTTPS-only transport for the external Astra Linux Agent.
 * The caller supplies credentials from the platform's protected secret store.
 * A certificate pin is mandatory; the default trust chain is never bypassed.
 */
@Singleton
open class HodsAgentClient @Inject constructor(
    private val baseClient: OkHttpClient
) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    open suspend fun connectionFor(
        baseUrl: String,
        agentId: String,
        certificatePin: String,
        securityManager: SecurityManager
    ): HodsAgentConnection {
        val token = securityManager.getSecret(HodsSecrets.agentTokenSecretId(agentId))
            ?: throw IllegalStateException("HODS Agent credential is not configured in Android Keystore")
        return HodsAgentConnection(baseUrl.trimEnd('/'), token, certificatePin)
    }

    suspend fun pair(
        baseUrl: String,
        pairingCode: String,
        clientInstanceId: String,
        certificatePin: String,
        securityManager: SecurityManager
    ): HodsAgentPairingResult = withContext(Dispatchers.IO) {
        require(pairingCode.isNotBlank()) { "HODS Agent pairing code is required" }
        require(certificatePin.isNotBlank()) { "HODS Agent TLS pin is required" }
        val base = baseUrl.trimEnd('/')
        val uri = java.net.URI(base)
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) {
            "HODS Agent URL must use HTTPS"
        }
        val pinned = baseClient.newBuilder()
            .certificatePinner(CertificatePinner.Builder().add(uri.host, "sha256/$certificatePin").build())
            .build()
        val body = JSONObject()
            .put("pairing_code", pairingCode)
            .put("client_instance_id", clientInstanceId)
            .toString().toRequestBody(jsonType)
        val request = Request.Builder().url("$base/api/v1/pair").post(body)
            .header("Accept", "application/json").build()
        val paired = pinned.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("HODS Agent pairing HTTP ${response.code}: ${text.take(256)}")
            JSONObject(text)
        }
        val agentId = paired.getString("agent_id")
        val credential = paired.getString("credential")
        require(paired.getString("tls_fingerprint") == certificatePin) {
            "HODS Agent TLS fingerprint differs from the pinned certificate"
        }
        securityManager.storeSecret(HodsSecrets.agentTokenSecretId(agentId), credential)
        val connection = HodsAgentConnection(base, credential, certificatePin)
        try {
            val identity = call(pinned, connection, "$base/api/v1/agent", "GET")
            require(identity.optString("agent_id") == agentId &&
                identity.optString("platform") == "ASTRA_LINUX" &&
                identity.optString("os_release") == "1.8.6") {
                "Paired endpoint is not a supported Astra Linux SE 1.8.6 HODS Agent"
            }
            HodsAgentPairingResult(
                agentId = agentId,
                runtimeId = identity.optString("runtime_id"),
                platform = identity.optString("platform"),
                connection = connection.copy(bearerToken = ""),
                capabilities = identity.optJSONArray("capabilities")?.let { values ->
                    (0 until values.length()).map { values.optString(it) }
                } ?: emptyList()
            )
        } catch (error: Exception) {
            securityManager.deleteSecret(HodsSecrets.agentTokenSecretId(agentId))
            throw error
        }
    }

    open suspend fun execute(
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
            .put("trace_id", request.traceId)
            .put("parent_operation_id", request.parentOperationId)
            .put("conversation_id", request.conversationId)
            .put("request_id", request.requestId)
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
                require(result.optString("operation_id") == request.operationId &&
                    result.optString("trace_id") == request.traceId) {
                    "HODS Agent returned a mismatched OperationContext"
                }
                return@withContext HodsAgentExecutionResult(
                    executionId = request.executionId,
                    operationId = result.getString("operation_id"),
                    traceId = result.getString("trace_id"),
                    finalState = result.getString("final_state"),
                    startedAt = result.getString("started_at"),
                    finishedAt = result.getString("finished_at"),
                    exitCode = if (result.isNull("exit_code")) null else result.optInt("exit_code"),
                    summary = result.optString("result_summary").take(2048),
                    metrics = result.optJSONObject("metrics") ?: JSONObject(),
                    parentOperationId = if (result.isNull("parent_operation_id")) null else result.optString("parent_operation_id"),
                    conversationId = if (result.isNull("conversation_id")) null else result.optString("conversation_id"),
                    requestId = if (result.isNull("request_id")) null else result.optString("request_id")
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
            if (url.endsWith("/api/v1/executions")) {
                builder.header("Idempotency-Key", body?.optString("execution_id").orEmpty())
            }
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
