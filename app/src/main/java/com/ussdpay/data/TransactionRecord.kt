package com.ussdpay.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "transactions")
data class TransactionRecord(
    @PrimaryKey val id: String, // UUID or backend generated Txn ID
    val timestamp: Long,
    val type: String, // "BALANCE", "SEND_MOBILE", "SEND_VPA", "MINI_STATEMENT"
    val amount: String?,
    val recipient: String?,
    val status: String, // "SUCCESS", "FAILED"
    val rawResponse: String,
    val errorMessage: String?
)
