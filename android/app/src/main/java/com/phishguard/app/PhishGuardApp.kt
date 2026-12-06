package com.phishguard.app

import android.app.Application
import com.phishguard.app.data.Settings
import com.phishguard.app.gmail.GmailSync
import com.phishguard.app.ml.Scanner
import com.phishguard.app.notify.Notifier

class PhishGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannel(this)
        if (Settings(this).gmailAccount != null) GmailSync.schedule(this)
        Thread { runCatching { Scanner.warmUp(this) } }.start()
    }
}
