package com.ussdpay.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "api_keys")
data class ApiKeyEntity(
    @PrimaryKey val keyHash: String,
    val name: String,
    val createdAt: Long,
    val lastUsedAt: Long
)
