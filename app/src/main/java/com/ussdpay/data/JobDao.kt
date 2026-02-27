package com.ussdpay.data

import androidx.room.*

@Dao
interface JobDao {
    @Insert
    suspend fun insertJob(job: JobEntity)

    @Update
    suspend fun updateJob(job: JobEntity)

    @Delete
    suspend fun deleteJob(job: JobEntity)

    @Query("SELECT * FROM jobs WHERE jobId = :jobId")
    suspend fun getJobById(jobId: String): JobEntity?

    @Query("SELECT * FROM jobs WHERE agentId = :agentId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getJobsByAgent(agentId: String, limit: Int = 100): List<JobEntity>

    @Query("SELECT * FROM jobs WHERE status = :status ORDER BY createdAt ASC")
    suspend fun getJobsByStatus(status: String): List<JobEntity>

    @Query("SELECT * FROM jobs WHERE agentId = :agentId AND status IN (:statuses) ORDER BY createdAt DESC")
    suspend fun getAgentJobsByStatus(agentId: String, statuses: List<String>): List<JobEntity>

    @Query("SELECT * FROM jobs WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getQueuedJobs(limit: Int = 10): List<JobEntity>

    @Query("SELECT * FROM jobs WHERE status = 'RUNNING' AND lastAttemptAt < :timeoutBefore")
    suspend fun getStuckJobs(timeoutBefore: Long = System.currentTimeMillis() - 5 * 60 * 1000): List<JobEntity>

    @Query("SELECT * FROM jobs WHERE expiresAt < :now")
    suspend fun getExpiredJobs(now: Long = System.currentTimeMillis()): List<JobEntity>

    @Query("SELECT COUNT(*) FROM jobs WHERE status = :status")
    suspend fun countJobsByStatus(status: String): Int

    @Query("SELECT COUNT(*) FROM jobs WHERE agentId = :agentId AND status IN (:statuses)")
    suspend fun countAgentJobs(agentId: String, statuses: List<String>): Int

    @Query("UPDATE jobs SET status = :newStatus, notes = :notes WHERE jobId = :jobId")
    suspend fun updateJobStatus(jobId: String, newStatus: String, notes: String? = null)

    @Query("DELETE FROM jobs WHERE expiresAt < :before")
    suspend fun deleteExpiredJobs(before: Long = System.currentTimeMillis())

    @Query("SELECT * FROM jobs WHERE agentId = :agentId AND createdAt > :since ORDER BY createdAt DESC")
    suspend fun getAgentJobsSince(agentId: String, since: Long): List<JobEntity>
}
