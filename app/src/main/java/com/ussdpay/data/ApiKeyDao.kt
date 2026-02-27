package com.ussdpay.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface ApiKeyDao {
    @Query("SELECT * FROM api_keys")
    suspend fun getAllApiKeys(): List<ApiKeyEntity>

    @Query("SELECT * FROM api_keys WHERE keyHash = :hash LIMIT 1")
    suspend fun getApiKeyByHash(hash: String): ApiKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApiKey(apiKey: ApiKeyEntity)

    @Update
    suspend fun updateApiKey(apiKey: ApiKeyEntity)

    @Query("DELETE FROM api_keys WHERE keyHash = :hash")
    suspend fun deleteApiKey(hash: String)
}
