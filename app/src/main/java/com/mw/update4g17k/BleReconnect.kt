package com.mw.update4g17k

/** Main-thread only. One pending start or deadline, even when the SDK retries internally. */
internal class BleReconnect(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val enabled: () -> Boolean,
    private val ready: () -> Boolean,
    private val reset: (String) -> Unit,
    private val connect: (String) -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var pending: Runnable? = null

    private var qrDeadline: Long? = null
    var waitingForQrRetry = false
        private set

    fun cancel() {
        qrDeadline = null
        waitingForQrRetry = false
        cancelPending()
    }

    private fun cancelPending() {
        pending?.let(remove)
        pending = null
    }

    private fun later(delay: Long, action: () -> Unit) {
        val job = object : Runnable {
            override fun run() {
                if (pending !== this) return
                pending = null
                waitingForQrRetry = false
                if (enabled() && !ready()) action()
            }
        }
        pending = job
        post(job, delay)
    }

    fun select(previous: Boolean, fromQr: Boolean = false) {
        cancel()
        if (ready()) return
        if (previous) reset("manual selection")
        resume("user-connect", if (previous) 350L else 0L, fromQr)
    }

    fun sessionReady() {
        if (waitingForQrRetry) return
        cancelPending()
        // The first session may be followed immediately by an identity deletion.
        qrDeadline = qrDeadline?.let { minOf(it, nowMs() + 3_000L) }
    }

    fun identityCreated() {
        qrDeadline = null
    }

    fun retryInitialQr(): Boolean {
        val until = qrDeadline ?: return false
        if (nowMs() >= until) return false
        cancel()
        waitingForQrRetry = true
        resume("qr-retry", 2_000L)
        return true
    }

    fun resume(reason: String, delay: Long, fromQr: Boolean = false) {
        if (pending != null) return
        later(delay) {
            if (fromQr) qrDeadline = nowMs() + 15_000L
            // Arm before calling the SDK so callbacks cannot extend the deadline.
            later(15_000L) {
                reset("15s session timeout")
                resume("timeout retry", 1_000L)
            }
            connect(reason)
        }
    }
}
