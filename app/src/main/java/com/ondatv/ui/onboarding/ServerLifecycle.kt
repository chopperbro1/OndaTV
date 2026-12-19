package com.ondatv.ui.onboarding

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes start/stop commands for the local LAN pairing and config HTTP
 * servers so rapid lifecycle transitions (e.g. ON_STOP -> ON_START) always
 * finish stopping before starting a fresh session and end in the desired state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ServerLifecycle(
    private val scope: CoroutineScope,
    private val onStart: () -> Unit,
    private val onStop: () -> Unit,
    private val isRunning: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private val lock = Any()
    private val mutex = Mutex()
    private var desired = false
    private var closed = false

    fun start() {
        synchronized(lock) {
            if (closed) return
            desired = true
        }
        scope.launch(dispatcher) {
            mutex.withLock {
                reconcile()
            }
        }
    }

    fun stop() {
        synchronized(lock) { desired = false }
        scope.launch(dispatcher) {
            mutex.withLock {
                // Stop first so active sessions and pairing codes are always
                // invalidated on backgrounding, then reconcile in case a rapid
                // ON_START has already flipped desired back to true.
                onStop()
                reconcile()
            }
        }
    }

    fun close() {
        synchronized(lock) {
            desired = false
            closed = true
        }
        onStop()
    }

    private fun reconcile() {
        val shouldRun = synchronized(lock) { desired && !closed }
        if (shouldRun) {
            if (!isRunning()) {
                onStart()
                if (synchronized(lock) { !desired || closed }) {
                    onStop()
                }
            }
        } else if (isRunning()) {
            onStop()
        }
    }
}
