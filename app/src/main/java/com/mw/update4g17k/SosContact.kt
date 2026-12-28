package com.mw.update4g17k

/** A picked or saved label belongs to one number. A typed label remains a draft
 * when the phone changes and needs an explicit decision before reassignment. */
internal class SosNameDraft(number: String, name: String) {
    private var boundNumber = compactWatchPhone(number)
    private var boundName = name
    private var manual = false

    fun bind(number: String, name: String) {
        boundNumber = compactWatchPhone(number)
        boundName = name
        manual = false
    }

    fun typed(number: String, name: String) {
        if (name == label(number)) return
        boundNumber = compactWatchPhone(number)
        boundName = name
        manual = true
    }

    fun label(number: String): String =
        if (manual || boundNumber == compactWatchPhone(number)) boundName else ""

    fun needsApproval(number: String) =
        manual && boundName.isNotBlank() && compactWatchPhone(number) != boundNumber
}

// Source labels keep a phone-only caller ID distinct from the actual watch name.
internal fun SosSetting.summary(phoneName: String? = null): String {
    if (number.isEmpty()) return "등록된 번호 없음"
    val title = name?.takeIf { it.isNotBlank() } ?: SosCallerId.clean(phoneName)?.let { "$it  ·  휴대폰" }
    val details = "•••• " + number.takeLast(4) + if (enabled) "   ·   사용 중" else "   ·   꺼짐"
    return if (title == null) details else "$title\n$details"
}

// A 20-byte switch event says nothing about support for the name extension.
internal fun SosSetting?.withSwitchUpdate(event: SosSetting): SosSetting? =
    if (this != null && number == event.number) copy(enabled = event.enabled) else null

internal fun SosSetting.confirmedDetails(): String {
    if (number.isEmpty()) return "등록된 번호 없음 · SOS 꺼짐"
    val state = if (enabled) "SOS 사용 중" else "SOS 꺼짐"
    return listOf(name?.takeIf { it.isNotBlank() } ?: "워치에 저장된 이름 없음", number, state)
        .joinToString("\n")
}
