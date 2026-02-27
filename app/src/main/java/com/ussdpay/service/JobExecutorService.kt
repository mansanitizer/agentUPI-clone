package com.ussdpay.service

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.ussdpay.data.JobDao
import com.ussdpay.data.JobEntity
import com.ussdpay.data.JobStatus
import com.ussdpay.engine.UssdPayEngine
import kotlinx.coroutines.*
import timber.log.Timber

/**
 * Phase 2: Background job executor.
 *
 * Polls the `jobs` table for QUEUED entries, executes them via
 * [UssdPayEngine], and stores the results back into Room.
 *
 * Design rules:
 * - Only ONE job may run at a time (USSD is a serial protocol).
 * - Retries use a simple linear back-off (5 s × attempt).
 * - Stuck RUNNING jobs (>5 min) are reset to QUEUED so they can be retried.
 */
class JobExecutorService(
    private val jobDao: JobDao,
    private val engine: UssdPayEngine
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val gson = Gson()

    // Serialized executor: only one USSD job at a time
    private val ussdDispatcher = Dispatchers.Main.limitedParallelism(1)

    fun start() {
        Timber.i("JobExecutorService: starting poll loop")
        scope.launch { recoverStuckJobs() }
        scope.launch { pollLoop() }
        scope.launch { cleanupExpiredJobs() }
    }

    fun stop() {
        Timber.i("JobExecutorService: stopping")
        scope.cancel()
    }

    // -------------------------------------------------------------------------
    // Main poll loop — checks for QUEUED jobs every 2 s
    // -------------------------------------------------------------------------

    private suspend fun pollLoop() {
        while (scope.isActive) {
            try {
                val jobs = jobDao.getQueuedJobs(limit = 1)
                if (jobs.isNotEmpty()) {
                    executeJob(jobs[0])
                }
            } catch (e: Exception) {
                Timber.e(e, "JobExecutor: poll loop error")
            }
            delay(2_000)
        }
    }

    // -------------------------------------------------------------------------
    // Job execution
    // -------------------------------------------------------------------------

    private suspend fun executeJob(job: JobEntity) {
        Timber.i("JobExecutor: picking up job ${job.jobId} (${job.jobType}), attempt ${job.attemptCount + 1}/${job.maxAttempts}")

        // Mark RUNNING
        val running = job.copy(
            status = JobStatus.RUNNING.name,
            startedAt = System.currentTimeMillis(),
            attemptCount = job.attemptCount + 1,
            lastAttemptAt = System.currentTimeMillis()
        )
        jobDao.updateJob(running)

        val startMs = System.currentTimeMillis()

        try {
            val result = withContext(ussdDispatcher) {
                dispatch(job)
            }

            val duration = System.currentTimeMillis() - startMs
            Timber.i("JobExecutor: job ${job.jobId} finished in ${duration}ms — success=${result.success}")

            jobDao.updateJob(running.copy(
                status = if (result.success) JobStatus.SUCCESS.name else JobStatus.FAILED.name,
                responsePayload = gson.toJson(result.payload),
                errorMessage = result.error,
                completedAt = System.currentTimeMillis()
            ))

        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startMs
            Timber.e(e, "JobExecutor: job ${job.jobId} threw after ${duration}ms")

            val shouldRetry = running.attemptCount < running.maxAttempts
            val backoffMs = running.attemptCount * 5_000L

            jobDao.updateJob(running.copy(
                status = if (shouldRetry) JobStatus.QUEUED.name else JobStatus.FAILED.name,
                errorMessage = e.message,
                nextRetryAt = if (shouldRetry) System.currentTimeMillis() + backoffMs else null
            ))
        }
    }

    /**
     * Dispatches the job to the right [UssdPayEngine] call.
     * Runs on [ussdDispatcher] (Main, serialised) because USSD is single-channel.
     */
    private suspend fun dispatch(job: JobEntity): JobResult {
        val payload = parsePayload(job.requestPayload)

        return when (job.jobType) {
            "balance_check" -> {
                val result = engine.checkBalance()
                JobResult(
                    success = result.success,
                    payload = buildMap {
                        put("balance", result.parsedData["balance"])
                        put("rawResponse", result.rawResponse)
                        put("exchanges", result.exchanges.size)
                    },
                    error = result.error
                )
            }

            "send_money" -> {
                val recipient = payload["recipient"] as? String
                    ?: throw IllegalArgumentException("send_money requires 'recipient'")
                val amount = payload["amount"] as? String
                    ?: throw IllegalArgumentException("send_money requires 'amount'")
                val remarks = payload["remarks"] as? String ?: "payment"

                val result = if (recipient.contains("@")) {
                    engine.sendMoney(recipient, amount, remarks)
                } else {
                    engine.sendMoneyByMobile(recipient, amount, remarks)
                }

                JobResult(
                    success = result.success,
                    payload = buildMap {
                        put("txnId", result.parsedData["txnId"])
                        put("amount", result.parsedData["amount"] ?: amount)
                        put("recipient", recipient)
                        put("rawResponse", result.rawResponse)
                    },
                    error = result.error
                )
            }

            "get_statement" -> {
                val result = engine.miniStatement()
                val lines = result.parsedData
                    .filter { it.key.startsWith("line_") }
                    .toSortedMap()
                    .values.toList()

                JobResult(
                    success = result.success,
                    payload = buildMap {
                        put("lines", lines)
                        put("count", lines.size)
                        put("rawResponse", result.rawResponse)
                    },
                    error = result.error
                )
            }

            else -> throw IllegalArgumentException("Unknown job type: ${job.jobType}")
        }
    }

    // -------------------------------------------------------------------------
    // Maintenance tasks
    // -------------------------------------------------------------------------

    /**
     * On startup, reset any jobs that were stuck RUNNING (e.g. app killed mid-job).
     */
    private suspend fun recoverStuckJobs() {
        val stuck = jobDao.getStuckJobs()
        if (stuck.isNotEmpty()) {
            Timber.w("JobExecutor: recovering ${stuck.size} stuck job(s)")
            stuck.forEach { job ->
                val shouldRetry = job.attemptCount < job.maxAttempts
                jobDao.updateJob(job.copy(
                    status = if (shouldRetry) JobStatus.QUEUED.name else JobStatus.FAILED.name,
                    errorMessage = "Recovered after unexpected restart",
                    nextRetryAt = if (shouldRetry) System.currentTimeMillis() + 5_000L else null
                ))
            }
        }
    }

    /** Delete jobs that have passed their 24-hour expiry, once per hour. */
    private suspend fun cleanupExpiredJobs() {
        while (scope.isActive) {
            try {
                jobDao.deleteExpiredJobs()
            } catch (e: Exception) {
                Timber.e(e, "JobExecutor: cleanup error")
            }
            delay(60 * 60 * 1_000L) // every hour
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun parsePayload(json: String): Map<String, Any> {
        return try {
            val type = object : TypeToken<Map<String, Any>>() {}.type
            gson.fromJson(json, type) ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }
}

private data class JobResult(
    val success: Boolean,
    val payload: Map<String, Any?>,
    val error: String? = null
)
