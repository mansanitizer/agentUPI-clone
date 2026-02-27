package com.ussdpay.api

import com.google.gson.Gson
import com.ussdpay.data.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.util.*
import kotlinx.coroutines.delay
import timber.log.Timber
import java.util.UUID

/**
 * Job queue routes for asynchronous operation execution.
 * Allows agents to queue operations and poll their status.
 */
class JobManagementRoutes(
    private val jobDao: JobDao,
    private val agentDao: AgentDao
) {
    private val gson = Gson()

    fun Route.configureJobRoutes() {
        // Submit a new job
        post("/api/v1/jobs") {
            val req = call.receive<CreateJobRequest>()
            val agentContext = call.attributes.getOrNull(KEY_AGENT_CONTEXT_ATTR)
            val agentId = agentContext?.agentId ?: throw IllegalArgumentException("Agent context required")

            Timber.i("New job submitted by $agentId: ${req.jobType}")

            // Validate job type
            val validJobTypes = listOf("balance_check", "send_money", "get_statement", "batch_send")
            require(validJobTypes.contains(req.jobType)) { "Invalid job type: ${req.jobType}" }

            // Create job entity
            val jobId = UUID.randomUUID().toString()
            val job = JobEntity(
                jobId = jobId,
                agentId = agentId,
                jobType = req.jobType,
                requestPayload = gson.toJson(req.payload),
                status = JobStatus.QUEUED.name,
                maxAttempts = req.maxAttempts ?: 3
            )

            jobDao.insertJob(job)
            Timber.i("Job queued: $jobId")

            call.respond(HttpStatusCode.Accepted, mapOf(
                "jobId" to jobId,
                "status" to JobStatus.QUEUED.name,
                "message" to "Job queued for processing",
                "estimatedWaitTime" to "< 5 seconds"
            ))
        }

        // Get job status
        get("/api/v1/jobs/{jobId}") {
            val jobId = call.parameters["jobId"] ?: throw IllegalArgumentException("jobId required")
            val job = jobDao.getJobById(jobId) ?: throw IllegalArgumentException("Job not found")

            call.respond(job.toDto())
        }

        // List jobs for current agent
        get("/api/v1/jobs") {
            val agentContext = call.attributes.getOrNull(KEY_AGENT_CONTEXT_ATTR)
            val agentId = agentContext?.agentId ?: throw IllegalArgumentException("Agent context required")

            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            val status = call.request.queryParameters["status"]?.uppercase()

            val jobs = if (status != null) {
                jobDao.getAgentJobsByStatus(agentId, listOf(status))
            } else {
                jobDao.getJobsByAgent(agentId, limit)
            }

            call.respond(mapOf(
                "jobId" to agentId,
                "jobs" to jobs.map { it.toDto() },
                "count" to jobs.size
            ))
        }

        // Poll for job completion (with long polling support)
        get("/api/v1/jobs/{jobId}/poll") {
            val jobId = call.parameters["jobId"] ?: throw IllegalArgumentException("jobId required")
            val job = jobDao.getJobById(jobId) ?: throw IllegalArgumentException("Job not found")

            // Check if job is complete
            if (job.status != JobStatus.QUEUED.name && job.status != JobStatus.RUNNING.name) {
                call.respond(job.toDto())
                return@get
            }

            // Optionally wait for completion (simple polling, not true long polling)
            // In production, use WebSockets or Server-Sent Events
            val timeout = call.request.queryParameters["timeout"]?.toLongOrNull() ?: 5000L
            val startTime = System.currentTimeMillis()

            while (System.currentTimeMillis() - startTime < timeout) {
                val updated = jobDao.getJobById(jobId) ?: return@get
                if (updated.status != JobStatus.QUEUED.name && updated.status != JobStatus.RUNNING.name) {
                    call.respond(updated.toDto())
                    return@get
                }
                kotlinx.coroutines.delay(500)
            }

            // Still running or queued
            val updated = jobDao.getJobById(jobId)
            call.respond(updated?.toDto() ?: mapOf("error" to "Job not found"))
        }

        // Cancel a job
        post("/api/v1/jobs/{jobId}/cancel") {
            val jobId = call.parameters["jobId"] ?: throw IllegalArgumentException("jobId required")
            val job = jobDao.getJobById(jobId) ?: throw IllegalArgumentException("Job not found")

            if (job.status == JobStatus.SUCCESS.name || job.status == JobStatus.CANCELLED.name) {
                call.respond(HttpStatusCode.BadRequest, mapOf(
                    "error" to "Cannot cancel job in ${job.status} state"
                ))
                return@post
            }

            jobDao.updateJobStatus(jobId, JobStatus.CANCELLED.name, "Cancelled by agent")
            Timber.i("Job cancelled: $jobId")

            call.respond(mapOf(
                "success" to true,
                "jobId" to jobId,
                "status" to JobStatus.CANCELLED.name
            ))
        }

        // Get job results (for completed jobs)
        get("/api/v1/jobs/{jobId}/result") {
            val jobId = call.parameters["jobId"] ?: throw IllegalArgumentException("jobId required")
            val job = jobDao.getJobById(jobId) ?: throw IllegalArgumentException("Job not found")

            if (job.status == JobStatus.QUEUED.name || job.status == JobStatus.RUNNING.name) {
                call.respond(HttpStatusCode.Accepted, mapOf(
                    "status" to "Job still processing",
                    "jobId" to jobId
                ))
                return@get
            }

            call.respond(mapOf(
                "jobId" to jobId,
                "status" to job.status,
                "result" to if (job.responsePayload != null) gson.fromJson(job.responsePayload, Map::class.java) else null,
                "error" to job.errorMessage,
                "completedAt" to job.completedAt
            ))
        }

        // Admin: Get queued jobs
        get("/api/v1/admin/jobs/queued") {
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 10
            val jobs = jobDao.getQueuedJobs(limit)

            call.respond(mapOf(
                "jobs" to jobs.map { it.toDto() },
                "count" to jobs.size
            ))
        }

        // Admin: Get stuck jobs (timeouts)
        get("/api/v1/admin/jobs/stuck") {
            val jobs = jobDao.getStuckJobs()

            call.respond(mapOf(
                "jobs" to jobs.map { it.toDto() },
                "count" to jobs.size
            ))
        }

        // Admin: Job statistics
        get("/api/v1/admin/jobs/stats") {
            val queued = jobDao.countJobsByStatus(JobStatus.QUEUED.name)
            val running = jobDao.countJobsByStatus(JobStatus.RUNNING.name)
            val succeeded = jobDao.countJobsByStatus(JobStatus.SUCCESS.name)
            val failed = jobDao.countJobsByStatus(JobStatus.FAILED.name)

            call.respond(mapOf(
                "queued" to queued,
                "running" to running,
                "succeeded" to succeeded,
                "failed" to failed,
                "total" to (queued + running + succeeded + failed)
            ))
        }
    }
}

// Request/Response DTOs

data class CreateJobRequest(
    val jobType: String,  // "balance_check", "send_money", etc.
    val payload: Map<String, Any>,  // Job-specific payload
    val maxAttempts: Int? = 3,
    val priority: String = "NORMAL"  // NORMAL, HIGH, LOW
)

data class JobDto(
    val jobId: String,
    val agentId: String,
    val jobType: String,
    val status: String,
    val attemptCount: Int,
    val createdAt: Long,
    val startedAt: Long?,
    val completedAt: Long?,
    val errorMessage: String?,
    val hasResult: Boolean
)

// Utility extensions

fun JobEntity.toDto(): JobDto {
    return JobDto(
        jobId = jobId,
        agentId = agentId,
        jobType = jobType,
        status = status,
        attemptCount = attemptCount,
        createdAt = createdAt,
        startedAt = startedAt,
        completedAt = completedAt,
        errorMessage = errorMessage,
        hasResult = responsePayload != null
    )
}

// Agents context key is defined in ApiServer.kt (KEY_AGENT_CONTEXT_ATTR)
