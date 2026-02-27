package com.ussdpay.api

import com.ussdpay.data.AgentEntity
import com.ussdpay.data.AgentCapability
import com.ussdpay.data.CapabilityHelper

/**
 * Holds the context of the currently authenticated agent/user making an API request.
 * Used for authorization checks and audit logging.
 */
data class AgentContext(
    val agentId: String? = null,  // null = unauthenticated/API key only
    val agent: AgentEntity? = null,
    val capabilities: Set<AgentCapability> = emptySet()
) {
    fun hasCapability(capability: AgentCapability): Boolean {
        return capabilities.contains(capability)
    }

    fun hasAnyCapability(vararg caps: AgentCapability): Boolean {
        return caps.any { capabilities.contains(it) }
    }

    fun hasAllCapabilities(vararg caps: AgentCapability): Boolean {
        return caps.all { capabilities.contains(it) }
    }

    val isAuthenticated: Boolean
        get() = agentId != null && agent != null

    val isSystem: Boolean
        get() = agentId == null

    companion object {
        val SYSTEM = AgentContext()  // System/device context (all capabilities)
        val ANONYMOUS = AgentContext()  // Unauthenticated context (no capabilities)
    }
}

/**
 * Exception thrown when authorization check fails
 */
class AuthorizationException(
    val requiredCapability: AgentCapability?,
    message: String
) : SecurityException(message)
