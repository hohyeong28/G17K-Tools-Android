package com.mw.update4g17k

internal data class OtaCheck(
    val address: String,
    val firmware: FirmwareVersion,
    val ui: FirmwareVersion?
) {
    fun failed(detail: String): FirmwareOta.State = FirmwareOta.State(
        "업데이트 결과를 확인하지 못했습니다.\n$detail\n\n워치가 켜지고 연결되면 재확인하세요. 파일은 다시 전송하지 않습니다.",
        false, this
    )

    // The automatic pass has one initial read plus five retries. Each manual tap
    // requests one more read. Neither path has access to the OTA file streams.
    fun verify(
        manual: Boolean,
        progress: (String) -> Unit,
        session: () -> Long?,
        pause: (Long) -> Unit = { Thread.sleep(it) },
        read: (OtaCheck) -> Pair<FirmwareVersion, String?>
    ): FirmwareOta.State {
        val retries = if (manual) 0 else 5
        for (attempt in 0..retries) {
            val before = session()
            progress(when {
                attempt > 0 -> "3초 후 펌웨어 버전 재조회  $attempt / $retries"
                manual -> "워치 연결 확인 중…"
                else -> "워치 재연결 완료\n3초 후 설치된 펌웨어 버전을 확인합니다."
            })
            pause(3000L)
            val actual = try {
                check(before != null && session() == before) { "워치 연결이 안정되지 않았습니다." }
                progress(if (attempt == 0) "설치된 펌웨어 버전 확인 중…"
                    else "펌웨어 버전 재조회 중…  $attempt / $retries")
                read(this)
            } catch (e: InterruptedException) {
                throw e
            } catch (e: WrongWatch) {
                return failed(e.message.orEmpty())
            } catch (e: Exception) {
                if (attempt < retries) continue
                return failed(e.message ?: "펌웨어 버전 조회 실패")
            }
            try {
                checkInstalledVersion(firmware, actual.first)
            } catch (e: IllegalStateException) {
                return failed(e.message.orEmpty())
            }
            val notice = ui?.let { uiResult(it, actual.second) }.orEmpty()
            val result = "펌웨어 업데이트 완료\n워치 펌웨어 버전  $firmware"
            return if (notice.isEmpty()) FirmwareOta.State(result, false)
                else FirmwareOta.State("$result\n\n$notice", false, this)
        }
        error("Invalid retry count")
    }

    private class WrongWatch : IllegalStateException("다른 워치가 연결됐습니다.")

    fun readFrom(device: String, io: DbIo): Pair<FirmwareVersion, String?> {
        if (device != address) throw WrongWatch()
        val version = FirmwareVersion.parse(io.firmwareVersion(verification = true))
        return version to if (version == firmware && ui != null) io.uiVersion() else null
    }
}
