package com.mw.update4g17k

internal const val BNT_PATH = "Download/BnTDB"
internal const val BNT_ROOT_ID = "primary:$BNT_PATH"
internal const val STORAGE_PROVIDER = "com.android.externalstorage.documents"

internal data class FolderGrant(val uri: String, val provider: String?, val id: String) {
    fun matches(path: String) = provider == STORAGE_PROVIDER &&
        id.trimEnd('/').equals(path, ignoreCase = true)
}

// A saved URI from an opaque provider was validated by display name in the picker.
// Android's storage provider exposes the path, so reject even a saved child URI.
internal fun selectRootGrant(grants: List<FolderGrant>, saved: String?): FolderGrant? =
    grants.firstOrNull { it.matches(BNT_ROOT_ID) }
        ?: grants.firstOrNull { it.provider != STORAGE_PROVIDER && it.uri == saved }

internal fun shouldRequestRoot(hasRoot: Boolean, declined: Boolean, alreadyChecked: Boolean) =
    !hasRoot && !declined && !alreadyChecked

internal class FolderLookupFailure(val duplicate: Boolean, message: String) : IllegalStateException(message)

internal fun folderId(grant: FolderGrant, child: String, children: () -> List<Pair<String, String>>): String {
    check(grant.provider != STORAGE_PROVIDER || grant.matches(BNT_ROOT_ID)) { "BnTDB 상위 폴더를 선택하세요." }
    val matches = children().filter { it.first.equals(child, ignoreCase = true) }
    if (matches.isEmpty()) throw FolderLookupFailure(false, "$BNT_PATH/$child 폴더가 없습니다. 폴더와 파일을 확인하세요.")
    if (matches.size != 1) throw FolderLookupFailure(true, "$child 폴더가 중복되어 있습니다.")
    return matches.single().second
}
