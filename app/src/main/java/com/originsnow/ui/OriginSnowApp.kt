package com.originsnow.ui

import android.app.Application

class OriginSnowApp : Application() {

    override fun onCreate() {
        super.onCreate()
        XposedServiceRepository.init(this)
    }
}
