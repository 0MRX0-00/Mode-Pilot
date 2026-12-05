package com.voltstage.game

import android.app.Application
import com.voltstage.game.session.SessionCoordinator

class VoltStageApp : Application() {
    lateinit var coordinator: SessionCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        coordinator = SessionCoordinator(this)
        coordinator.init()
    }
}
