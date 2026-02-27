package com.ussdpay

import android.app.Application
import timber.log.Timber

class USSDPayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Timber.plant(Timber.DebugTree())
        Timber.d("USSDPay application started")
    }
}
