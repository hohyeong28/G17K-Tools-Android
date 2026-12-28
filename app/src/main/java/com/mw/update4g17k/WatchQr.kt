package com.mw.update4g17k

import java.net.URI
import java.util.Locale

internal object WatchQr {
    const val TIMEOUT_MS = 15_000L
    private val address = Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")
    private val paths = setOf("/SF12_Energy_G17K/index.html", "/SF12_SMA_Energy_G17K/index.html")

    // Parse the binding guide locally. Never navigate to a scanned URL.
    fun parse(text: String): String? {
        if (text.length > 512) return null
        val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || !uri.rawAuthority.equals("api.iot-solution.net", true)
            || uri.rawPath !in paths || uri.rawFragment != null) return null
        val mac = uri.rawQuery?.split('&')?.singleOrNull { it.substringBefore('=').equals("mac", true) }
            ?.substringAfter('=', "")?.replace("%3A", ":", ignoreCase = true)?.uppercase(Locale.ROOT) ?: return null
        return mac.takeIf { address.matches(it) && it != "00:00:00:00:00:00" && it != "FF:FF:FF:FF:FF:FF" }
    }

    fun matches(target: String, found: String, name: String?) =
        target.equals(found, true) && name != null && isFitmadeY(name)
}
