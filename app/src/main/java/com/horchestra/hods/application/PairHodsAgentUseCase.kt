package com.horchestra.hods.application

import com.horchestra.hods.agent.HodsAgentClient
import com.horchestra.hods.data.DevelopmentAgentEntity
import com.horchestra.hods.data.dao.DevelopmentAgentDao
import com.horchestra.security.SecurityManager
import org.json.JSONArray
import java.util.UUID
import javax.inject.Inject

/** Pairs the remote Astra Agent and registers its verified identity in HODS Room. */
class PairHodsAgentUseCase @Inject constructor(
    private val client: HodsAgentClient,
    private val securityManager: SecurityManager,
    private val agents: DevelopmentAgentDao
) {
    suspend operator fun invoke(
        baseUrl: String,
        oneTimePairingCode: String,
        certificatePin: String,
        clientInstanceId: String = UUID.randomUUID().toString()
    ): DevelopmentAgentEntity {
        val paired = client.pair(
            baseUrl = baseUrl,
            pairingCode = oneTimePairingCode,
            clientInstanceId = clientInstanceId,
            certificatePin = certificatePin,
            securityManager = securityManager
        )
        require(paired.capabilities.isNotEmpty()) { "HODS Agent returned no execution capabilities" }
        val entity = DevelopmentAgentEntity(
            id = paired.agentId,
            agentType = "DEVELOPER",
            runtimeId = paired.runtimeId,
            platform = if (paired.platform == "ASTRA_LINUX") "LINUX" else paired.platform,
            capabilitiesJson = org.json.JSONObject()
                .put("capabilities", JSONArray(paired.capabilities))
                .put("base_url", baseUrl.trimEnd('/'))
                .put("certificate_pin", certificatePin)
                .put("platform_detail", paired.platform)
                .put("os_release", "1.8.6")
                .toString(),
            status = "ONLINE",
            lastHeartbeat = System.currentTimeMillis()
        )
        agents.upsert(entity)
        return entity
    }
}
