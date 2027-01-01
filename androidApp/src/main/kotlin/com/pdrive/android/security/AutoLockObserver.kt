package com.pdrive.android.security

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Observes whole-app foreground/background transitions and enforces the 2-minute
 * background auto-lock proactively via a main-looper timer (even if the user never
 * brings the app back to the foreground).
 */
class AutoLockObserver(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val onBackgrounded: () -> Unit,
    private val onForegrounded: () -> Unit,
    private val onTimeout: () -> Unit = {}
) : DefaultLifecycleObserver {

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 2L * 60L * 1000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val lockRunnable = Runnable { onTimeout() }

    override fun onStop(owner: LifecycleOwner) {
        onBackgrounded()
        handler.removeCallbacks(lockRunnable)
        handler.postDelayed(lockRunnable, timeoutMillis)
    }

    override fun onStart(owner: LifecycleOwner) {
        handler.removeCallbacks(lockRunnable)
        onForegrounded()
    }

    fun attach() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    fun detach() {
        handler.removeCallbacks(lockRunnable)
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
    }
}
