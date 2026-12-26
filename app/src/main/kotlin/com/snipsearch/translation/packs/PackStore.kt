package com.snipsearch.translation.packs

import android.content.Context
import com.snipsearch.translation.ondevice.LanguagePacks
import com.snipsearch.translation.ondevice.PackFiles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * Installed language packs, one directory per direction under [root] (the app's no-backup storage, so packs
 * are never backed up or transferred). This package is the only code in the app that writes files, and it
 * only ever writes Mozilla's model files: never screen content, OCR output or translations.
 *
 * A direction is installed into a staging directory and renamed into place once every file has matched the
 * catalog, so a direction is either complete or absent. Its `files.sha256` lists the hashes it was installed
 * with; a pack whose hashes are no longer in the catalog is treated as absent and can be downloaded again.
 * Each file is hashed again once per process before its first use.
 */
internal class PackStore(
    private val root: File,
    private val graphs: (String) -> ByteArray,
    private val catalog: (String) -> CatalogDirection? = PackCatalog::direction,
) : LanguagePacks {
    private val verified = HashSet<String>()

    @Volatile
    private var installed: Set<String>? = null

    init {
        root.listFiles()?.filter { it.name.startsWith(STAGING) }?.forEach { it.deleteRecursively() }
    }

    override val pairs: Set<String>
        get() = installed ?: synchronized(this) { installed ?: scan().also { installed = it } }

    private fun scan(): Set<String> = root.listFiles().orEmpty().mapNotNull { dir ->
        val direction = catalog(dir.name) ?: return@mapNotNull null
        dir.name.takeIf { manifest(File(dir, MANIFEST)) == expected(direction) }
    }.toSet()

    override fun open(pair: String): PackFiles {
        val direction = requireNotNull(catalog(pair)) { "no catalog entry for $pair" }
        require(pair in pairs) { "no pack for $pair" }
        val dir = File(root, pair)
        synchronized(this) {
            if (pair !in verified) {
                for (file in direction.files) {
                    val path = File(dir, file.name)
                    if (path.length() != file.size || sha256(path) != file.sha256) {
                        delete(pair)
                        throw IOException("$pair/${file.name} no longer matches; deleted")
                    }
                }
                verified += pair
            }
        }
        // Most directions share one vocabulary; en-ja, en-ko, en-zh and zh_hant-en have one per language.
        val split = direction.files.any { it.name == TARGET_VOCABULARY }
        val vocabulary = map(File(dir, if (split) SOURCE_VOCABULARY else VOCABULARY))
        return PackFiles(
            model = map(File(dir, "model.bin")),
            vocabulary = vocabulary,
            shortlist = map(File(dir, "lex.bin")),
            targetVocabulary = if (split) map(File(dir, TARGET_VOCABULARY)) else vocabulary,
            graph = graphs,
        )
    }

    /** A new staging directory for [direction]; pass it to [prepare] once every file is in it. */
    fun stage(direction: CatalogDirection): File {
        root.mkdirs()
        return File(root, "$STAGING${direction.pair}").apply {
            deleteRecursively()
            if (!mkdirs()) throw IOException("can't create a staging directory")
        }
    }

    /** Do slow verification before taking the download lock. Only the rename needs to exclude cancellation. */
    fun prepare(direction: CatalogDirection, staging: File): () -> Unit {
        for (file in direction.files) {
            val path = File(staging, file.name)
            if (path.length() != file.size || sha256(path) != file.sha256) throw IOException("${file.name} doesn't match the catalog")
        }
        File(staging, MANIFEST).writeText(expected(direction).joinToString("\n"))
        return {
            synchronized(this) {
                val target = File(root, direction.pair)
                target.deleteRecursively()
                if (!staging.renameTo(target)) throw IOException("can't install ${direction.pair}")
                verified += direction.pair
                installed = null
            }
        }
    }

    /** Removes a direction. A model already loaded keeps working from its mapping until it is released. */
    fun delete(pair: String) = synchronized(this) {
        File(root, pair).deleteRecursively()
        verified -= pair
        installed = null
    }

    /** Free space where packs are stored. */
    val usableSpace: Long get() = (root.takeIf { it.exists() } ?: root.parentFile ?: root).usableSpace

    private fun expected(direction: CatalogDirection) = direction.files.map { "${it.sha256}  ${it.name}" }

    private fun manifest(file: File): List<String>? = runCatching { file.readLines().filter(String::isNotBlank) }.getOrNull()

    /** Maps a file read-only; the mapping outlives the descriptor, and the file being deleted. */
    private fun map(file: File): ByteBuffer = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }

    companion object {
        private const val STAGING = ".staging-"
        private const val MANIFEST = "files.sha256"
        private const val VOCABULARY = "vocab.spm"
        private const val SOURCE_VOCABULARY = "srcvocab.spm"
        private const val TARGET_VOCABULARY = "trgvocab.spm"

        /** The app's packs, in no-backup storage, with the graphs bundled in assets. */
        fun forApp(context: Context): PackStore {
            val app = context.applicationContext
            return PackStore(File(app.noBackupFilesDir, "translation-packs"), graphs = { name ->
                app.assets.open("translation/graphs/$name").use { it.readBytes() }
            })
        }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHex()
        }

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
