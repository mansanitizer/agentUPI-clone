package com.ussdpay.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [TransactionRecord::class, ApiKeyEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun apiKeyDao(): ApiKeyDao
}
