package com.mw.update4g17k

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.provider.ContactsContract.CommonDataKinds.Phone

internal object CallerIdResolver {
    private val number = Regex("""\+?[\d(][\d\s().-]{1,30}\d""")
    private val generic = setOf("incoming call", "전화 수신", "수신 전화", "전화가 왔습니다", "전화", "来电")

    fun display(name: String, phone: String, fallback: String, lookup: (String) -> String?): String {
        val title = name.trim().takeUnless { it.lowercase() in generic }.orEmpty()
        if (title.isNotEmpty() && !number.matches(title)) return title
        val digits = phone.trim().takeIf(number::matches) ?: title.takeIf(number::matches)
        return if (digits == null) fallback else lookup(digits)?.takeIf { it.isNotBlank() } ?: digits
    }

    data class Incoming(val title: String, val phone: String = "")

    // Never truncate digits to fit a packet. A partial number could identify a different caller.
    fun normalize(raw: String): String? {
        val text = raw.trim().replace(Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069]"), "")
        if (!number.matches(text)) return null
        val digits = text.filter { it in '0'..'9' }
        if (digits.length !in 3..20) return null
        return if (text.startsWith("+")) "+$digits" else digits
    }

    private val hidden = setOf("발신번호표시제한", "발신자표시제한", "발신자정보없음", "알수없음",
        "private", "private number", "unknown", "unknown caller", "restricted", "no caller id", "anonymous")

    fun incoming(name: String, phone: String, byPhone: (String) -> String?,
                 byName: (String) -> String?): Incoming {
        val title = name.trim().takeUnless { it.lowercase() in generic }.orEmpty()
        val lower = title.lowercase()
        if (lower in hidden || lower.replace(" ", "") in hidden || '*' in title || '•' in title)
            return Incoming(title)
        val fromTitle = normalize(title)
        val dialed = normalize(phone) ?: fromTitle
        val label = title.takeIf { it.isNotEmpty() && fromTitle == null && !number.matches(it) }
        if (dialed != null) {
            val saved = byPhone(dialed)?.trim()?.takeIf { it.isNotEmpty() && normalize(it) == null }
            return Incoming(saved ?: label ?: dialed, dialed)
        }
        if (label == null) return Incoming("발신자 정보 없음")
        return Incoming(label, byName(label).orEmpty())
    }

    // Some dialers expose only the display name. Do not pick an arbitrary contact or line.
    fun uniquePhone(context: Context, name: String): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            return null
        return runCatching {
            context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME),
                "${Phone.DISPLAY_NAME} = ?", arrayOf(name), null)?.use { rows ->
                var result: String? = null
                while (rows.moveToNext()) {
                    if (rows.getString(1) != name) continue
                    val phone = normalize(rows.getString(0).orEmpty()) ?: return@use null
                    if (result != null && result != phone) return@use null
                    result = phone
                }
                result
            }
        }.getOrNull()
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
