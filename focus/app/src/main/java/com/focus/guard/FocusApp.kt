package com.focus.guard

import android.app.Application
import com.focus.guard.data.Store
import com.focus.guard.filter.Filters

class FocusApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        // Un plantage est note (ecran Diagnostic) avant que le systeme ne ferme Focus : sur le telephone, c'est le
        // seul moyen de savoir ce qui s'est passe sans le brancher au PC.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { Store.recordCrash(thread.name, error) }
            previous?.uncaughtException(thread, error)
        }
        Filters.init(this)
    }
}
