package dev.kaggle.rocky

import android.app.Application

class RockyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
    }
}
