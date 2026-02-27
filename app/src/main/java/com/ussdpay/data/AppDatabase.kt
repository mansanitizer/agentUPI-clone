package com.ussdpay.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        TransactionRecord::class,
        ApiKeyEntity::class,
        AgentEntity::class,
        JobEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun apiKeyDao(): ApiKeyDao
    abstract fun agentDao(): AgentDao
    abstract fun jobDao(): JobDao
}
