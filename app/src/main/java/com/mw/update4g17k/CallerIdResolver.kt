package com.mw.update4g17k

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup

internal object CallerIdResolver {
    private val number = Regex("""\+?[\d(][\d\s().-]{1,30}\d""")
    private val generic = setOf("incoming call", "전화 수신", "수신 전화", "전화가 왔습니다", "전화", "来电")

    fun display(name: String, phone: String, fallback: String, lookup: (String) -> String?): String {
        val title = name.trim().takeUnless { it.lowercase() in generic }.orEmpty()
        if (title.isNotEmpty() && !number.matches(title)) return title
        val digits = phone.trim().takeIf(number::matches) ?: title.takeIf(number::matches)
        return if (digits == null) fallback else lookup(digits)?.takeIf { it.isNotBlank() } ?: digits
    }

    fun lookup(context: Context, number: String): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return runCatching {
            val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
    }
}
