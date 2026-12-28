package com.pdrive.android.security

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * Observes whole-app foreground/background transitions so the vault auto-locks
 * after 2 minutes in the background (Blueprint Section 4 & Phase 4).
 */
class AutoLockObserver(
    private val onBackgrounded: () -> Unit,
    private val onForegrounded: () -> Unit
) : DefaultLifecycleObserver {

    override fun onStop(owner: LifecycleOwner) {
        onBackgrounded()
    }

    override fun onStart(owner: LifecycleOwner) {
        onForegrounded()
    }

    fun attach() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    fun detach() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
    }
}
