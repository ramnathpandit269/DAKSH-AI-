package com.daksh.assistant.system

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Window
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates screen-on (`FLAG_KEEP_SCREEN_ON` for active Activity & Overlay windows)
 * and a bounded `PowerManager.PARTIAL_WAKE_LOCK` (max 3 minutes safety timeout)
 * whenever Daksh is:
 *  (a) running a multi-step task,
 *  (b) actively listening, or
 *  (c) speaking TTS (including background scheduled/notification cues).
 *
 * All tokens auto-expire at 3 minutes as a fail-safe and release immediately on
 * completion, error, cancel, TTS finish, or lifecycle teardown so battery is never drained.
 */
object KeepAwakeController {

    const val TOKEN_TASK = "task:loop"
    private const val MAX_WAKE_LOCK_MS = 3L * 60L * 1000L // 3 minutes hard safety cap
    private const val WAKE_LOCK_TAG = "Daksh:KeepAwakePartialLock"

    private data class ActiveReason(
        val holdWakeLock: Boolean,
        val expiresAtMs: Long,
    )

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeReasons = ConcurrentHashMap<String, ActiveReason>()

    @Volatile
    private var partialWakeLock: PowerManager.WakeLock? = null

    private val _isScreenKeepOnFlow = MutableStateFlow(false)
    val isScreenKeepOnFlow: StateFlow<Boolean> = _isScreenKeepOnFlow.asStateFlow()

    private val safetyTimeoutRunnable = Runnable {
        pruneExpiredAndSync()
    }

    fun setActive(
        context: Context,
        token: String,
        active: Boolean,
        holdWakeLock: Boolean = true,
    ) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()

        synchronized(lock) {
            if (active) {
                activeReasons[cleanToken] = ActiveReason(
                    holdWakeLock = holdWakeLock,
                    expiresAtMs = now + MAX_WAKE_LOCK_MS,
                )
            } else {
                activeReasons.remove(cleanToken)
            }
            syncStateLocked(appCtx, now)
        }
    }

    fun releaseByPrefix(context: Context, prefix: String) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        synchronized(lock) {
            activeReasons.keys.removeIf { it.startsWith(prefix) }
            syncStateLocked(appCtx, now)
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            activeReasons.clear()
            mainHandler.removeCallbacks(safetyTimeoutRunnable)
            _isScreenKeepOnFlow.value = false
            releaseWakeLockLocked()
        }
    }

    fun applyWindowKeepScreenOn(window: Window?, keepOn: Boolean) {
        if (window == null) return
        val applyBlock = Runnable {
            runCatching {
                if (keepOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyBlock.run()
        } else {
            mainHandler.post(applyBlock)
        }
    }

    private fun pruneExpiredAndSync() {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            activeReasons.entries.removeIf { it.value.expiresAtMs <= now }
            syncStateLocked(appContext = null, nowMs = now)
        }
    }

    private fun syncStateLocked(appContext: Context?, nowMs: Long) {
        activeReasons.entries.removeIf { it.value.expiresAtMs <= nowMs }
        val shouldKeepScreenOn = activeReasons.isNotEmpty()
        if (_isScreenKeepOnFlow.value != shouldKeepScreenOn) {
            _isScreenKeepOnFlow.value = shouldKeepScreenOn
        }

        val shouldHoldWakeLock = activeReasons.values.any { it.holdWakeLock }
        mainHandler.removeCallbacks(safetyTimeoutRunnable)

        if (shouldHoldWakeLock) {
            val nextExpiryMs = activeReasons.values.minOfOrNull { (it.expiresAtMs - nowMs).coerceAtLeast(1_000L) }
                ?: MAX_WAKE_LOCK_MS
            mainHandler.postDelayed(safetyTimeoutRunnable, nextExpiryMs + 250L)
            if (appContext != null) {
                acquireWakeLockLocked(appContext)
            }
        } else {
            releaseWakeLockLocked()
            if (shouldKeepScreenOn) {
                val nextExpiryMs = activeReasons.values.minOfOrNull { (it.expiresAtMs - nowMs).coerceAtLeast(1_000L) }
                    ?: MAX_WAKE_LOCK_MS
                mainHandler.postDelayed(safetyTimeoutRunnable, nextExpiryMs + 250L)
            }
        }
    }

    private fun acquireWakeLockLocked(appContext: Context) {
        runCatching {
            val wl = partialWakeLock ?: run {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }.also { partialWakeLock = it }
            }
            if (!wl.isHeld) {
                wl.acquire(MAX_WAKE_LOCK_MS)
            } else {
                // Refresh bounded 3-minute timeout safely without ref-count inflation.
                wl.acquire(MAX_WAKE_LOCK_MS)
            }
        }
    }

    private fun releaseWakeLockLocked() {
        runCatching {
            val wl = partialWakeLock
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }
    }
}
