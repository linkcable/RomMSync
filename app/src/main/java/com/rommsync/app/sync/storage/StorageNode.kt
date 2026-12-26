package com.rommsync.app.sync.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Minimal filesystem abstraction so save sync works identically on plain paths (All Files
 * Access) and on SAF document trees (emulators that keep saves under `Android/data/...`).
 *
 * [id] is a stable string that round-trips through [StorageResolver.resolve]:
 *  - plain files: the absolute path
 *  - SAF: `<treeUri>#<relative/path>`
 */
interface StorageNode {
    val id: String
    val name: String
    val isDirectory: Boolean
    val length: Long
    val lastModified: Long
    fun exists(): Boolean
    fun children(): List<StorageNode>
    fun child(name: String): StorageNode?
    fun openInput(): InputStream
    /** Opens for writing, truncating existing content. */
    fun openOutput(): OutputStream
    fun createFile(name: String): StorageNode
    fun createDirectory(name: String): StorageNode
    /** Renames in place; returns the node under its new name. */
    fun renameTo(newName: String): StorageNode
    /** Recursive delete. */
    fun delete(): Boolean
    fun parent(): StorageNode?
}

/** A node backed by `java.io.File`. Renames are atomic on the same filesystem. */
class FileNode(val file: File) : StorageNode {
    override val id: String get() = file.absolutePath
    override val name: String get() = file.name
    override val isDirectory: Boolean get() = file.isDirectory
    override val length: Long get() = file.length()
    override val lastModified: Long get() = file.lastModified()
    override fun exists() = file.exists()
    override fun children(): List<StorageNode> = file.listFiles()?.map(::FileNode).orEmpty()
    override fun child(name: String): StorageNode? = File(file, name).takeIf { it.exists() }?.let(::FileNode)
    override fun openInput(): InputStream = FileInputStream(file)
    override fun openOutput(): OutputStream = FileOutputStream(file, false)
    override fun createFile(name: String): StorageNode =
        FileNode(File(file, name).apply { parentFile?.mkdirs(); if (!exists()) createNewFile() })
    override fun createDirectory(name: String): StorageNode = FileNode(File(file, name).apply { mkdirs() })
    override fun renameTo(newName: String): StorageNode {
        val target = File(file.parentFile, newName)
        if (!file.renameTo(target)) throw java.io.IOException("Could not rename ${file.name} → $newName")
        return FileNode(target)
    }
    override fun delete(): Boolean = file.deleteRecursively()
    override fun parent(): StorageNode? = file.parentFile?.let(::FileNode)
}

/** A node inside a SAF document tree the user granted persistable access to. */
class SafNode(
    private val context: Context,
    private val treeUri: Uri,
    private val relativePath: String,
    private val doc: DocumentFile,
) : StorageNode {
    override val id: String get() = "$treeUri#$relativePath"
    override val name: String get() = doc.name ?: relativePath.substringAfterLast('/')
    override val isDirectory: Boolean get() = doc.isDirectory
    override val length: Long get() = doc.length()
    override val lastModified: Long get() = doc.lastModified()
    override fun exists() = doc.exists()

    private fun childPath(n: String) = if (relativePath.isEmpty()) n else "$relativePath/$n"

    override fun children(): List<StorageNode> =
        doc.listFiles().map { SafNode(context, treeUri, childPath(it.name.orEmpty()), it) }

    override fun child(name: String): StorageNode? =
        doc.findFile(name)?.let { SafNode(context, treeUri, childPath(name), it) }

    override fun openInput(): InputStream = context.contentResolver.openInputStream(doc.uri)
        ?: throw FileNotFoundException(doc.uri.toString())

    override fun openOutput(): OutputStream = context.contentResolver.openOutputStream(doc.uri, "wt")
        ?: throw FileNotFoundException(doc.uri.toString())

    override fun createFile(name: String): StorageNode {
        doc.findFile(name)?.let { return SafNode(context, treeUri, childPath(name), it) }
        // MIME octet-stream keeps providers from appending an extension.
        val created = doc.createFile("application/octet-stream", name)
            ?: throw java.io.IOException("SAF provider refused to create $name")
        return SafNode(context, treeUri, childPath(created.name ?: name), created)
    }

    override fun createDirectory(name: String): StorageNode {
        doc.findFile(name)?.takeIf { it.isDirectory }?.let { return SafNode(context, treeUri, childPath(name), it) }
        val created = doc.createDirectory(name) ?: throw java.io.IOException("SAF provider refused to create $name/")
        return SafNode(context, treeUri, childPath(name), created)
    }

    override fun renameTo(newName: String): StorageNode {
        if (!doc.renameTo(newName)) throw java.io.IOException("SAF rename failed: $name → $newName")
        val parentPath = relativePath.substringBeforeLast('/', "")
        return SafNode(context, treeUri, if (parentPath.isEmpty()) newName else "$parentPath/$newName", doc)
    }

    override fun delete(): Boolean = doc.delete()

    override fun parent(): StorageNode? {
        if (relativePath.isEmpty()) return null
        val parentDoc = doc.parentFile ?: return null
        return SafNode(context, treeUri, relativePath.substringBeforeLast('/', ""), parentDoc)
    }

    companion object {
        fun root(context: Context, treeUri: Uri): SafNode? {
            val doc = DocumentFile.fromTreeUri(context, treeUri) ?: return null
            return SafNode(context, treeUri, "", doc)
        }
    }
}

@Singleton
class StorageResolver @Inject constructor(@ApplicationContext private val context: Context) {

    /** Resolves a profile root or a node id produced by [StorageNode.id]. */
    fun resolve(id: String): StorageNode? {
        if (!id.startsWith("content://")) return FileNode(File(id))
        val treeUri = Uri.parse(id.substringBefore('#'))
        val rel = id.substringAfter('#', "")
        var node: StorageNode = SafNode.root(context, treeUri) ?: return null
        for (segment in rel.split('/').filter { it.isNotEmpty() }) {
            node = node.child(segment) ?: return null
        }
        return node
    }

    fun hasSafPermission(uriString: String): Boolean {
        if (!uriString.startsWith("content://")) return true
        val uri = Uri.parse(uriString.substringBefore('#'))
        return context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
    }

    companion object {
        /**
         * Converts a SAF tree URI on primary storage (`.../tree/primary%3AROMs%2Fgba`) to a plain
         * path (`/storage/emulated/0/ROMs/gba`). With All Files Access, plain paths are faster and
         * survive app reinstalls. Returns null for SD cards/`Android/data` trees that need SAF.
         */
        fun treeUriToPath(uri: Uri): String? {
            val docId = runCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
            val volume = docId.substringBefore(':')
            val rel = docId.substringAfter(':', "")
            val base = when {
                volume.equals("primary", true) -> android.os.Environment.getExternalStorageDirectory().absolutePath
                volume.matches(Regex("[0-9A-F]{4}-[0-9A-F]{4}", RegexOption.IGNORE_CASE)) -> "/storage/$volume"
                else -> return null
            }
            return if (rel.isEmpty()) base else "$base/$rel"
        }
    }
}
