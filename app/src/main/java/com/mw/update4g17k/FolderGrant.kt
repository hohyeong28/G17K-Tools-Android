package com.mw.update4g17k

internal const val BNT_PATH = "Download/BnTDB"
internal const val BNT_ROOT_ID = "primary:$BNT_PATH"
internal const val STORAGE_PROVIDER = "com.android.externalstorage.documents"

internal data class FolderGrant(val uri: String, val provider: String?, val id: String) {
    fun matches(path: String) = provider == STORAGE_PROVIDER &&
        id.trimEnd('/').equals(path, ignoreCase = true)
}

// Only grants still present in Android's persisted read permissions are eligible.
// A provider-specific tree ID may be opaque, so prefer the actual saved URI.
internal fun selectGrant(grants: List<FolderGrant>, saved: String?, child: String): FolderGrant? =
    grants.firstOrNull { it.uri == saved }
        ?: grants.firstOrNull { it.matches(BNT_ROOT_ID) }
        ?: grants.firstOrNull { it.matches("$BNT_ROOT_ID/$child") }

internal fun folderId(grant: FolderGrant, child: String, children: () -> List<Pair<String, String>>): String {
    if (grant.matches("$BNT_ROOT_ID/$child")) return grant.id
    val matches = children().filter { it.first.equals(child, ignoreCase = true) }
    check(matches.isNotEmpty()) { "$BNT_PATH/$child 폴더가 없습니다. 폴더와 파일을 확인하세요." }
    check(matches.size == 1) { "$child 폴더가 중복되어 있습니다." }
    return matches.single().second
}
