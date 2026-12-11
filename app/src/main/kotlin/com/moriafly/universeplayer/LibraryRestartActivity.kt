package com.moriafly.universeplayer

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock

/** Runs in its own process so the restored library opens with fresh database connections. */
internal class LibraryRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val previous = intent.getIntExtra(PreviousPid, -1)
        val manager = getSystemService(ActivityManager::class.java)
        fun previousAlive(): Boolean = manager.runningAppProcesses.orEmpty().any {
            it.pid == previous && it.uid == Process.myUid() && it.processName == packageName
        }
        if (previous > 0 && previous != Process.myPid() && previousAlive()) {
            Process.killProcess(previous)
        }
        val deadline = SystemClock.elapsedRealtime() + 3_000L
        val handler = Handler(Looper.getMainLooper())
        val reopen = object : Runnable {
            override fun run() {
                if (previousAlive() && SystemClock.elapsedRealtime() < deadline) {
                    handler.postDelayed(this, 40L)
                    return
                }
                startActivity(Intent.makeRestartActivityTask(ComponentName(this@LibraryRestartActivity, MainActivity::class.java)))
                finish()
            }
        }
        handler.post(reopen)
    }

    companion object {
        const val PreviousPid = "previous_pid"
    }
}
