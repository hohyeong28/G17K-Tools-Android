package com.mw.update4g17k

// Per BLE session. Use elapsedRealtime throughout, not the user's wall clock.
// Keep the baseline and deadline immutable so a worker can take one snapshot.
internal data class WeatherMovement(
    val sentGrid: Pair<Int, Int>? = null,
    val nextAutomatic: Long = 0L
) {
    companion object {
        const val CHECK_MS = 30 * 60_000L
        const val INTERVAL_MS = 20 * 60_000L
    }

    fun changed(grid: Pair<Int, Int>) = sentGrid != null && sentGrid != grid

    fun waitMs(grid: Pair<Int, Int>, watch: Boolean, now: Long): Long =
        if (watch || !changed(grid)) 0L else (nextAutomatic - now).coerceAtLeast(0L)

    // Initial sync, ordinary same-grid refreshes and watch replies don't start
    // or extend the movement cooldown. Watch replies still update the baseline.
    fun sent(grid: Pair<Int, Int>, watch: Boolean, now: Long): WeatherMovement {
        val deadline = if (!watch && changed(grid)) now + INTERVAL_MS else nextAutomatic
        return WeatherMovement(grid, deadline)
    }
}
