package com.mw.update4g17k

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup

/** Phone display only. Neither the watch record nor the dialled number is changed. */
internal object SosCallerId {
    private const val MAX_CHARS = 64
    private val phone = Regex("""\+?[0-9]{3,}""")
    private val invisible = Regex("[\u00ad\u061c\u200b\u200e\u200f\u202a-\u202e\u2060-\u206f\ufeff]")
    private val spaces = Regex("""[\p{Cc}\p{Z}]+""")

    private fun label(raw: String?): String? {
        if (raw == null) return null
        // Preserve emoji joiners and variation selectors, but exclude invisible-only names.
        val name = raw.replace(invisible, "").replace(spaces, " ").trim()
        return name.takeIf { value ->
            value.any { !it.isDigit() && it !in " +()-.,;#*/\u200c\u200d\ufe0e\ufe0f" }
        }
    }

    fun clean(raw: String?): String? {
        val name = label(raw) ?: return null
        if (name.codePointCount(0, name.length) <= MAX_CHARS) return name
        val end = name.offsetByCodePoints(0, MAX_CHARS - 1)
        return name.substring(0, end).trimEnd(' ', '\u200d') + "…"
    }

    internal class Contact(val number: String?, val normalized: String?, val displayName: String?)

    internal fun resolve(number: String, rows: Sequence<Contact>): String? {
        val target = compactWatchPhone(number)
        if (!phone.matches(target) || target.length > 17) return null
        var match: String? = null
        for (row in rows) {
            // PhoneLookup may include suffix matches. Let the provider establish country codes.
            if (compactWatchPhone(row.number.orEmpty()) != target &&
                compactWatchPhone(row.normalized.orEmpty()) != target) continue
            val candidate = label(row.displayName) ?: continue
            if (match != null && match != candidate) return null
            match = candidate
        }
        // Compare full names before shortening for the phone screen.
        return clean(match)
    }

    /** Call off the UI thread. Missing permission, provider failures and ambiguous names are silent. */
    fun lookup(context: Context, number: String): String? {
        val target = compactWatchPhone(number)
        if (!phone.matches(target) || target.length > 17) return null
        return runCatching {
            if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
                return null
            val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(target))
            val columns = arrayOf(PhoneLookup.NUMBER, PhoneLookup.NORMALIZED_NUMBER, PhoneLookup.DISPLAY_NAME)
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                val raw = cursor.getColumnIndexOrThrow(PhoneLookup.NUMBER)
                val normalized = cursor.getColumnIndexOrThrow(PhoneLookup.NORMALIZED_NUMBER)
                val name = cursor.getColumnIndexOrThrow(PhoneLookup.DISPLAY_NAME)
                resolve(target, sequence {
                    while (cursor.moveToNext()) {
                        yield(Contact(cursor.getString(raw), cursor.getString(normalized), cursor.getString(name)))
                    }
                })
            }
        }.getOrNull()
    }
}
