package com.ussdpay.data

import androidx.room.*

@Dao
interface AgentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAgent(agent: AgentEntity)

    @Update
    suspend fun updateAgent(agent: AgentEntity)

    @Delete
    suspend fun deleteAgent(agent: AgentEntity)

    @Query("SELECT * FROM agents WHERE agentId = :agentId")
    suspend fun getAgentById(agentId: String): AgentEntity?

    @Query("SELECT * FROM agents WHERE apiKeyHash = :apiKeyHash LIMIT 1")
    suspend fun getAgentByApiKey(apiKeyHash: String): AgentEntity?

    @Query("SELECT * FROM agents WHERE isActive = 1 ORDER BY lastSeenAt DESC")
    suspend fun getAllActiveAgents(): List<AgentEntity>

    @Query("SELECT * FROM agents ORDER BY createdAt DESC")
    suspend fun getAllAgents(): List<AgentEntity>

    @Query("UPDATE agents SET lastSeenAt = :timestamp WHERE agentId = :agentId")
    suspend fun updateLastSeen(agentId: String, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE agents SET isActive = :active WHERE agentId = :agentId")
    suspend fun setAgentActive(agentId: String, active: Boolean)

    @Query("SELECT COUNT(*) FROM agents WHERE isActive = 1")
    suspend fun countActiveAgents(): Int

    @Query("SELECT * FROM agents WHERE webhookUrl IS NOT NULL AND isActive = 1")
    suspend fun getAgentsWithWebhooks(): List<AgentEntity>
}
