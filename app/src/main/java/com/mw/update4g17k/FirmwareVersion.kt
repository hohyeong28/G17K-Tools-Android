package com.mw.update4g17k

internal data class FirmwareVersion(val major: Int, val minor: Int, val patch: Int) :
    Comparable<FirmwareVersion> {
    override fun compareTo(other: FirmwareVersion) =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString() = "$major.$minor.$patch"

    companion object {
        fun parse(raw: String): FirmwareVersion {
            val text = raw.trim().removePrefix("V").removePrefix("v")
            val fields = if (text.matches(Regex("[0-9]{3}"))) text.map { it.toString() }
                else text.split('.')
            check(fields.size == 3 && fields.all { it.matches(Regex("[0-9]+")) && it.toIntOrNull() != null }) {
                "워치 버전 형식을 확인하세요. ($raw)"
            }
            return FirmwareVersion(fields[0].toInt(), fields[1].toInt(), fields[2].toInt())
        }
    }
}

private val filePattern = Regex("""otam_main_new_[A-Za-z0-9]+_([0-9]{3})\.bin""", RegexOption.IGNORE_CASE)

internal fun firmwareFileVersion(name: String) =
    filePattern.matchEntire(name)?.let { FirmwareVersion.parse(it.groupValues[1]) }

internal fun latestFirmware(files: List<Pair<String, Long>>): FirmwareVersion {
    val candidates = files.mapNotNull { (name, size) ->
        firmwareFileVersion(name)?.let { it to size }
    }
    val latest = candidates.maxOfOrNull { it.first }
        ?: error("FIRMWARE 폴더에 유효한 펌웨어 파일이 없습니다.")
    val match = candidates.singleOrNull { it.first == latest }
        ?: error("최신 버전 $latest 파일이 여러 개입니다.")
    check(match.second > 0) { "펌웨어 파일 크기를 확인하세요. ($latest)" }
    return latest
}

internal fun firmwareResult(watch: FirmwareVersion, phone: FirmwareVersion) = when {
    watch == phone -> "최신 버전의 펌웨어입니다."
    watch > phone -> "워치 펌웨어가 더 최신입니다. 다운그레이드를 차단했습니다."
    else -> "새로운 펌웨어가 있습니다. 업데이트가 필요합니다."
}
