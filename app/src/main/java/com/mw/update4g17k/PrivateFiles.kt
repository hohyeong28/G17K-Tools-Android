package com.mw.update4g17k

import android.os.Build
import java.io.File

internal fun previousPrivateFile(file: File) = File(file.parentFile, file.name + ".old")

/** Both files live in the same app-private directory. */
internal fun replacePrivateFile(from: File, to: File): Boolean {
    require(from.parentFile == to.parentFile)
    if (Build.VERSION.SDK_INT >= 26) {
        java.nio.file.Files.move(from.toPath(), to.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        return true
    }
    return from.renameTo(to)
}
