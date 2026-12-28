package com.mw.update4g17k

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.InputStream

internal fun Uri.folderGrant() = FolderGrant(toString(), authority, DocumentsContract.getTreeDocumentId(this))

internal fun Context.savedBntRoot(): Uri? {
    val saved = getSharedPreferences("bntdb", Context.MODE_PRIVATE).getString("bnt_root_uri", null)
    val grants = contentResolver.persistedUriPermissions.mapNotNull { permission ->
        if (!permission.isReadPermission) null
        else runCatching { permission.uri.folderGrant() }.getOrNull()
    }
    return selectRootGrant(grants, saved)?.let { Uri.parse(it.uri) }
}

// Use the provider's child document IDs, keeping the original tree grant for every read.
internal fun ContentResolver.bntDirectory(tree: Uri, child: String): String =
    folderId(tree.folderGrant(), child) {
        val parent = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
        val dirs = mutableListOf<Pair<String, String>>()
        val cursor = query(uri, columns, null, null, null) ?: error("BnTDB 폴더를 읽을 수 없습니다.")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(2) == Document.MIME_TYPE_DIR) dirs.add(it.getString(0) to it.getString(1))
            }
        }
        dirs
    }

internal fun ContentResolver.validateBntRoot(tree: Uri) {
    val grant = tree.folderGrant()
    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, grant.id)
    val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    val cursor = query(doc, columns, null, null, null) ?: error("선택한 폴더를 읽을 수 없습니다.")
    cursor.use {
        check(it.moveToFirst() && it.getString(1) == Document.MIME_TYPE_DIR &&
            (if (grant.provider == STORAGE_PROVIDER) grant.matches(BNT_ROOT_ID)
             else it.getString(0).equals("BnTDB", ignoreCase = true))) {
            "내장 저장공간의 $BNT_PATH 폴더를 선택하세요."
        }
    }
}

/** Cache each directory listing only for the current verification pass. */
internal class ServerTree(private val resolver: ContentResolver, private val root: Uri) {
    private val serverId by lazy { resolver.bntDirectory(root, "SERVER") }
    private val listings = mutableMapOf<String, Map<String, String>>()

    private fun children(parent: String): Map<String, String> = listings.getOrPut(parent) {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(root, parent)
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID)
        val result = HashMap<String, String>()
        val cursor = resolver.query(uri, columns, null, null, null)
            ?: error("Download/BnTDB/SERVER 폴더와 읽기 권한을 확인하세요.")
        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(0)
                check(result.put(name, it.getString(1)) == null) { "중복 이름: $name" }
            }
        }
        result
    }

    fun open(path: String): InputStream {
        var id = serverId
        for (part in path.split('/')) {
            id = children(id)[part] ?: error("파일 누락: $path")
        }
        return resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(root, id))
            ?: error("읽기 실패: $path")
    }
}

