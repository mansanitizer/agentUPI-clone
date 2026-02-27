package com.ussdpay.api

import com.ussdpay.data.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import timber.log.Timber
import java.util.UUID
import java.security.MessageDigest

/**
 * Agent management routes for the ApiServer.
 * Provides CRUD operations for agent registration and management.
 */
class AgentManagementRoutes(
    private val agentDao: AgentDao
) {
    fun Route.configureAgentRoutes() {
        // List all agents
        get("/api/v1/agents") {
            Timber.d("GET /api/v1/agents")
            val agents = agentDao.getAllAgents()
            call.respond(mapOf(
                "agents" to agents.map { it.toSafeDto() },
                "count" to agents.size
            ))
        }

        // Register a new agent
        post("/api/v1/agents/register") {
            val req = call.receive<RegisterAgentRequest>()
            Timber.i("Registering new agent: ${req.name}")

            // Validate input
            require(req.name.isNotBlank()) { "Agent name is required" }
            require(req.capabilities.isNotEmpty()) { "At least one capability is required" }

            // Generate agent ID and API key
            val agentId = "agent-${UUID.randomUUID().toString().take(8)}"
            val apiKey = UUID.randomUUID().toString().replace("-", "")
            val apiKeyHash = hashApiKey(apiKey)

            // Parse and validate capabilities
            val capabilities = CapabilityHelper.parseFromStrings(req.capabilities)
            require(capabilities.isNotEmpty()) { "Invalid capabilities provided" }

            val agent = AgentEntity(
                agentId = agentId,
                apiKeyHash = apiKeyHash,
                name = req.name,
                description = req.description,
                capabilities = CapabilityHelper.serialize(capabilities),
                webhookUrl = req.webhookUrl,
                webhookSecret = req.webhookSecret,
                maxRequestsPerMinute = req.maxRequestsPerMinute ?: 10,
                notes = req.notes
            )

            agentDao.insertAgent(agent)
            Timber.i("Agent registered: $agentId")

            call.respond(HttpStatusCode.Created, mapOf(
                "agentId" to agentId,
                "apiKey" to apiKey,  // Only shown once at registration!
                "agent" to agent.toSafeDto(),
                "message" to "Agent registered successfully. Store the API key securely."
            ))
        }

        // Get agent details
        get("/api/v1/agents/{agentId}") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            call.respond(agent.toSafeDto())
        }

        // Update agent
        put("/api/v1/agents/{agentId}") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val req = call.receive<UpdateAgentRequest>()

            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            val updated = agent.copy(
                name = req.name ?: agent.name,
                description = req.description ?: agent.description,
                capabilities = req.capabilities?.let {
                    CapabilityHelper.serialize(CapabilityHelper.parseFromStrings(it))
                } ?: agent.capabilities,
                webhookUrl = req.webhookUrl ?: agent.webhookUrl,
                webhookSecret = req.webhookSecret ?: agent.webhookSecret,
                maxRequestsPerMinute = req.maxRequestsPerMinute ?: agent.maxRequestsPerMinute,
                notes = req.notes ?: agent.notes
            )

            agentDao.updateAgent(updated)
            Timber.i("Agent updated: $agentId")

            call.respond(updated.toSafeDto())
        }

        // Deactivate agent
        post("/api/v1/agents/{agentId}/deactivate") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            agentDao.setAgentActive(agentId, false)
            Timber.i("Agent deactivated: $agentId")

            call.respond(mapOf("success" to true, "message" to "Agent deactivated"))
        }

        // Activate agent
        post("/api/v1/agents/{agentId}/activate") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            agentDao.setAgentActive(agentId, true)
            Timber.i("Agent activated: $agentId")

            call.respond(mapOf("success" to true, "message" to "Agent activated"))
        }

        // Delete agent (hard delete)
        delete("/api/v1/agents/{agentId}") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            agentDao.deleteAgent(agent)
            Timber.w("Agent deleted: $agentId")

            call.respond(mapOf("success" to true, "message" to "Agent deleted"))
        }

        // Get agent stats
        get("/api/v1/agents/{agentId}/stats") {
            val agentId = call.parameters["agentId"] ?: throw IllegalArgumentException("agentId required")
            val agent = agentDao.getAgentById(agentId)
                ?: throw IllegalArgumentException("Agent not found")

            call.respond(mapOf(
                "agentId" to agentId,
                "isActive" to agent.isActive,
                "createdAt" to agent.createdAt,
                "lastSeenAt" to agent.lastSeenAt,
                "capabilities" to CapabilityHelper.deserialize(agent.capabilities).map { it.asString() }
            ))
        }
    }
}

// Request/Response DTOs

data class RegisterAgentRequest(
    val name: String,
    val description: String? = null,
    val capabilities: List<String>,  // e.g., ["can.check.balance", "can.send.money"]
    val webhookUrl: String? = null,
    val webhookSecret: String? = null,
    val maxRequestsPerMinute: Int? = null,
    val notes: String? = null
)

data class UpdateAgentRequest(
    val name: String? = null,
    val description: String? = null,
    val capabilities: List<String>? = null,
    val webhookUrl: String? = null,
    val webhookSecret: String? = null,
    val maxRequestsPerMinute: Int? = null,
    val notes: String? = null
)

data class AgentDto(
    val agentId: String,
    val name: String,
    val description: String?,
    val capabilities: List<String>,
    val isActive: Boolean,
    val createdAt: Long,
    val lastSeenAt: Long,
    val hasWebhook: Boolean
)

// Utility extensions

fun AgentEntity.toSafeDto(): AgentDto {
    return AgentDto(
        agentId = agentId,
        name = name,
        description = description,
        capabilities = CapabilityHelper.deserialize(capabilities).map { it.asString() },
        isActive = isActive,
        createdAt = createdAt,
        lastSeenAt = lastSeenAt,
        hasWebhook = webhookUrl != null
    )
}

fun hashApiKey(apiKey: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val hashBytes = digest.digest(apiKey.toByteArray())
    return hashBytes.joinToString("") { "%02x".format(it) }
}
