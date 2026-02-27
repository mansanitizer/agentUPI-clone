package com.ussdpay

import android.app.Application
import androidx.room.Room
import com.ussdpay.data.AppDatabase
import timber.log.Timber

class USSDPayApp : Application() {
    lateinit var database: AppDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        Timber.plant(Timber.DebugTree())
        Timber.d("USSDPay application started")

        database = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java, "ussdpay-db"
        )
        .fallbackToDestructiveMigration() // v1→v2: new agents/jobs tables
        .build()
    }
}
