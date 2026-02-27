package com.ussdpay.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index

/**
 * Represents an asynchronous job queued by an agent.
 * Allows agents to submit operations without waiting for completion.
 */
@Entity(
    tableName = "jobs",
    indices = [
        Index("agentId"),
        Index("status"),
        Index("createdAt")
    ]
)
data class JobEntity(
    @PrimaryKey
    val jobId: String,  // UUID

    val agentId: String,  // Which agent submitted this

    val jobType: String,  // "balance_check", "send_money", "get_statement", etc.

    // Request payload (JSON serialized)
    val requestPayload: String,

    // Job status: QUEUED, RUNNING, SUCCESS, FAILED, TIMEOUT
    var status: String = JobStatus.QUEUED.name,

    // Response payload (JSON, only filled when complete)
    var responsePayload: String? = null,

    var errorMessage: String? = null,

    var errorCode: String? = null,

    // Retry tracking
    var attemptCount: Int = 0,

    var maxAttempts: Int = 3,

    var lastAttemptAt: Long? = null,

    var nextRetryAt: Long? = null,

    // Timing
    val createdAt: Long = System.currentTimeMillis(),

    var startedAt: Long? = null,

    var completedAt: Long? = null,

    // Expiration: jobs older than this are considered stale
    val expiresAt: Long = System.currentTimeMillis() + (24 * 60 * 60 * 1000),  // 24 hours

    // Metadata
    var notes: String? = null
)

enum class JobStatus {
    QUEUED,      // Waiting to be picked up
    RUNNING,     // Currently executing
    SUCCESS,     // Completed successfully
    FAILED,      // Failed (no more retries)
    TIMEOUT,     // Execution timeout
    EXPIRED,     // Not picked up before expiration
    CANCELLED    // Manually cancelled
}

/**
 * Request payload for different job types
 */
sealed class JobRequest {
    abstract val jobType: String

    data class BalanceCheckRequest(
        override val jobType: String = "balance_check"
    ) : JobRequest()

    data class SendMoneyRequest(
        val recipient: String,
        val amount: String,
        val remarks: String = "payment",
        override val jobType: String = "send_money"
    ) : JobRequest()

    data class GetStatementRequest(
        override val jobType: String = "get_statement"
    ) : JobRequest()

    data class BatchSendRequest(
        val transfers: List<TransferItem>,
        override val jobType: String = "batch_send"
    ) : JobRequest() {
        data class TransferItem(
            val recipient: String,
            val amount: String,
            val remarks: String = "payment"
        )
    }
}

/**
 * Response payload structure
 */
data class JobResponse(
    val jobId: String,
    val status: String,
    val result: Map<String, Any>? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val duration: Long? = null  // milliseconds
)
