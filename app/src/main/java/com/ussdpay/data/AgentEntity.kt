package com.ussdpay.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Represents an external agent (bot, service, or orchestrator) that can
 * interface with USSDPay through the REST API.
 *
 * Agents are identified by their API key and can declare capabilities
 * like "can_send_money", "can_check_balance", etc.
 */
@Entity(tableName = "agents")
data class AgentEntity(
    @PrimaryKey
    val agentId: String,  // Unique identifier (e.g., "agent-anthropic-001")

    val apiKeyHash: String,  // Hashed API key for lookup

    val name: String,  // Human-readable name (e.g., "Anthropic Payment Agent")

    val description: String? = null,  // Agent description

    // Capabilities: JSON array of capability strings
    // e.g., ["can_check_balance", "can_send_money", "can_view_transactions"]
    val capabilities: String,  // Serialized set of capabilities

    // Webhook configuration
    val webhookUrl: String? = null,  // Optional callback URL for notifications

    val webhookSecret: String? = null,  // HMAC secret for webhook signing

    // Rate limiting (overrides default)
    val maxRequestsPerMinute: Int = 10,  // Requests per minute

    // Metadata
    val createdAt: Long = System.currentTimeMillis(),

    val lastSeenAt: Long = 0,  // Last API call timestamp

    val isActive: Boolean = true,  // Can this agent make requests?

    // Notes for operator
    val notes: String? = null
)

/**
 * Represents a declared agent capability.
 * Used for permission checks before executing operations.
 */
enum class AgentCapability {
    CAN_CHECK_BALANCE,
    CAN_SEND_MONEY,
    CAN_VIEW_TRANSACTIONS,
    CAN_RECEIVE_MONEY,
    CAN_MANAGE_ACCOUNTS,
    CAN_ACCESS_AUDIT_LOG,
    CAN_MANAGE_AGENTS,
    CAN_CONFIGURE_DEVICE;

    fun asString(): String = this.name.lowercase().replace("_", ".")

    companion object {
        fun fromString(str: String): AgentCapability? {
            return try {
                valueOf(str.uppercase().replace(".", "_"))
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * Helper to parse/serialize capability lists
 */
object CapabilityHelper {
    fun serialize(capabilities: Set<AgentCapability>): String {
        return capabilities.map { it.asString() }.sorted().joinToString(",")
    }

    fun deserialize(serialized: String): Set<AgentCapability> {
        if (serialized.isEmpty()) return emptySet()
        return serialized.split(",").mapNotNull { AgentCapability.fromString(it) }.toSet()
    }

    fun parseFromStrings(capabilityStrings: List<String>): Set<AgentCapability> {
        return capabilityStrings.mapNotNull { AgentCapability.fromString(it) }.toSet()
    }
}
