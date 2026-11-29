package com.lanchat

import android.app.Application
import com.lanchat.di.AppGraph

class LanChatApp : Application() {

    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: LanChatApp
            private set
    }
}
