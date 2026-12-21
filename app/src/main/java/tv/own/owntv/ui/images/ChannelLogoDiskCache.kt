package tv.own.owntv.ui.images

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

internal data class LogoAsset(val file: File, val revision: String)

/** Private, derived thumbnails, outside Android's disposable cache and excluded from device backup. */
internal class ChannelLogoDiskCache(val root: File, private val maxBytes: Long = 64L * 1024 * 1024) {
    companion object {
        const val MAX_THUMBNAIL_BYTES = 192 * 1024
        const val FAILURE_BACKOFF_MS = 10 * 60_000L
        const val POLICY_VERSION = 1
        const val MAX_TRANSIENT_ATTEMPTS = 3
        private const val MAX_DENIED_AGENTS = 8
        private val revisionPattern = Regex("[a-f0-9]{64}")
        fun key(url: String): String = digest(url.toByteArray(Charsets.UTF_8))
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .toHexString()
    }
    data class Record(val asset: LogoAsset?, val generation: Long, val attemptedGeneration: Long,
        val attemptedAt: Long, val etag: String?, val modified: String?, val retryAfterUntil: Long = 0,
        val policyVersion: Int = 0,
        val attemptedAppVersion: Int = 0,
        val transientAttempts: Int = 0,
        val thumbnailMissing: Boolean = false,
        val quotaEvicted: Boolean = false,
        val deniedAgents: Set<String> = emptySet(),
    ) {
        fun needsRefresh(generation: Long, now: Long): Boolean {
            if (now < retryAfterUntil) return false
            if (asset != null && this.generation >= generation) return false
            if (asset == null && policyVersion < POLICY_VERSION) return true
            if (asset == null && this.generation >= generation && this.generation == attemptedGeneration) return true
            return attemptedGeneration < generation || now < attemptedAt || now - attemptedAt >= FAILURE_BACKOFF_MS
        }
    }
    private var imageBytes: Long? = null
    init { require(maxBytes > 0) }

    @Synchronized fun read(key: String): Record {
        val properties = Properties()
        runCatching { File(root, "$key.properties").inputStream().use(properties::load) }
        val retryAfterUntil = properties.getProperty("retryAfterUntil")?.toLongOrNull() ?: 0
        val storedRevision = properties.getProperty("revision")
        val revision = storedRevision?.takeIf(revisionPattern::matches)
        val format = properties.getProperty("format")?.takeIf { it in setOf("webp", "png") } ?: "webp"
        val file = revision?.let { File(root, "$key-$it.$format") }?.takeIf { it.isFile && it.length() in 1..MAX_THUMBNAIL_BYTES }
        return Record(file?.let { LogoAsset(it, revision) }, properties.getProperty("generation")?.toLongOrNull() ?: -1,
            properties.getProperty("attemptedGeneration")?.toLongOrNull() ?: -1,
            properties.getProperty("attemptedAt")?.toLongOrNull() ?: 0,
            properties.getProperty("etag"), properties.getProperty("modified"),
            retryAfterUntil,
            properties.getProperty("policyVersion")?.toIntOrNull() ?: 0,
            properties.getProperty("attemptedAppVersion")?.toIntOrNull() ?: 0,
            properties.getProperty("transientAttempts")?.toIntOrNull()
                ?: if (retryAfterUntil > 0) 1 else 0,
            thumbnailMissing = revision != null && file == null,
            quotaEvicted = storedRevision == "quota-evicted",
            deniedAgents = properties.getProperty("deniedAgents")?.split(',')
                ?.filter(revisionPattern::matches)?.takeLast(MAX_DENIED_AGENTS)?.toSet().orEmpty(),
        )
    }

    /** Immutable content files + atomic metadata switch: failed refreshes cannot replace a valid logo. */
    @Synchronized fun save(key: String, bytes: ByteArray, generation: Long, now: Long, etag: String?, modified: String?,
        appVersion: Int = 0,
    ): LogoAsset {
        require(bytes.size in 12..MAX_THUMBNAIL_BYTES)
        require(bytes.size <= maxBytes)
        val format = when {
            bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
                bytes.copyOfRange(8, 12).contentEquals("WEBP".toByteArray()) -> "webp"
            bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> "png"
            else -> error("Unsupported logo thumbnail")
        }
        val revision = digest(bytes)
        val file = File(root, "$key-$revision.$format")
        val previous = read(key).asset?.file
        if (!file.isFile || file.length() != bytes.size.toLong() ||
            (previous != file && !file.readBytes().contentEquals(bytes))) {
            val total = imageBytes ?: root.listFiles().orEmpty().filter(::isImage).sumOf { it.length() }
            val previousSize = if (file.isFile) file.length() else 0L
            atomic(file) { it.write(bytes) }
            imageBytes = total - previousSize + bytes.size
        }
        metadata(key, revision, generation, generation, now, etag, modified, format = format,
            appVersion = appVersion)
        // Retain immutable revisions normally. Under pressure, reclaim the one we just replaced first.
        if ((imageBytes ?: 0) > maxBytes && previous != null && previous != file) evict(previous)
        if ((imageBytes ?: 0) > maxBytes) {
            for (candidate in root.listFiles().orEmpty().filter { isImage(it) && it != file }.sortedBy { it.lastModified() }) {
                if (imageBytes!! <= maxBytes) break
                evict(candidate)
            }
        }
        return LogoAsset(file, revision)
    }

    private fun evict(file: File) {
        val key = file.name.take(64)
        val record = read(key)
        val size = file.length()
        if (file.delete()) {
            imageBytes = imageBytes!! - size
            if (record.asset?.file == file) rememberQuotaEviction(key, record)
        }
    }

    private fun rememberQuotaEviction(key: String, record: Record) {
        // Keep the catalogue generation so the background repair does not refill a full cache.
        metadata(key, "quota-evicted", record.generation, record.attemptedGeneration, record.attemptedAt,
            null, null, record.retryAfterUntil, appVersion = record.attemptedAppVersion)
    }

    @Synchronized fun checked(key: String, record: Record, generation: Long, now: Long, success: Boolean,
        etag: String? = record.etag, modified: String? = record.modified, retryAfterUntil: Long = 0,
        appVersion: Int = 0, transientAttempts: Int = 0, deniedAgents: Set<String> = emptySet(),
    ) {
        metadata(key, record.asset?.revision, if (success) generation else record.generation, generation, now, etag, modified,
            retryAfterUntil, record.asset?.file?.extension ?: "webp", appVersion, transientAttempts, deniedAgents)
    }

    private fun metadata(key: String, revision: String?, generation: Long, attempted: Long, now: Long,
        etag: String?, modified: String?, retryAfterUntil: Long = 0, format: String = "webp",
        appVersion: Int = 0, transientAttempts: Int = 0, deniedAgents: Set<String> = emptySet(),
    ) {
        val data = Properties().apply {
            revision?.let { setProperty("revision", it) }
            setProperty("generation", generation.toString()); setProperty("attemptedGeneration", attempted.toString())
            setProperty("attemptedAt", now.toString())
            setProperty("retryAfterUntil", retryAfterUntil.toString())
            setProperty("policyVersion", POLICY_VERSION.toString())
            setProperty("format", format)
            setProperty("attemptedAppVersion", appVersion.toString())
            setProperty("transientAttempts", transientAttempts.toString())
            if (deniedAgents.isNotEmpty()) {
                setProperty("deniedAgents", deniedAgents.toList().takeLast(MAX_DENIED_AGENTS).joinToString(","))
            }
            etag?.let { setProperty("etag", it) }; modified?.let { setProperty("modified", it) }
        }
        atomic(File(root, "$key.properties")) { data.store(it, null) }
    }

    private fun atomic(destination: File, write: (java.io.OutputStream) -> Unit) {
        check(root.mkdirs() || root.isDirectory)
        val temporary = File(root, UUID.randomUUID().toString() + ".part")
        try {
            temporary.outputStream().use { write(it); it.fd.sync() }
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }

    internal fun newDownload(): File {
        check(root.mkdirs() || root.isDirectory)
        return File.createTempFile("logo-", ".part", root)
    }

    private fun isImage(file: File): Boolean = file.extension == "webp" || file.extension == "png"

    private fun isMetadata(file: File): Boolean = file.extension == "properties"

    /** Only entries present at the start of the catalogue walk can be classified as inactive. */
    @Synchronized fun pruneCandidates(): MutableSet<String> =
        root.listFiles().orEmpty().filter(::isMetadata).mapTo(mutableSetOf()) { it.nameWithoutExtension }

    /** Inactive/orphaned logos go first. A fixed disk ceiling still applies to unusually large lists. */
    @Synchronized fun pruneInactive(inactive: Set<String>): Set<String> {
        val removed = mutableSetOf<String>()
        val files = root.listFiles().orEmpty()
        val metadataFiles = files.filter(::isMetadata)
        val referenced = metadataFiles.associate { it.nameWithoutExtension to read(it.nameWithoutExtension).asset?.file?.name }
        var total = 0L
        val remaining = files.filter { file ->
            if (!isImage(file)) return@filter false
            val referencedImage = file.name == referenced[file.name.take(64)]
            if (!referencedImage && file.delete()) return@filter false
            total += file.length()
            true
        }
        if (total > maxBytes) {
            val ordered = remaining.map { it to it.lastModified() }.sortedWith(
                compareByDescending<Pair<File, Long>> { (file, _) ->
                    val key = file.name.take(64)
                    file.name != referenced[key] || key in inactive
                }.thenBy { it.second },
            )
            for ((file, _) in ordered) {
                if (total <= maxBytes) break
                val key = file.name.take(64)
                val record = if (file.name == referenced[key]) read(key) else null
                val size = file.length()
                if (file.delete()) {
                    total -= size
                    if (record != null) {
                        rememberQuotaEviction(key, record)
                        removed.add(key)
                    }
                }
            }
        }
        metadataFiles.filter { it.nameWithoutExtension in inactive && referenced[it.nameWithoutExtension] == null }.forEach { it.delete() }
        // Stale staging files only; a live writer never loses its temporary file.
        val cutoff = System.currentTimeMillis() - 60 * 60_000L
        files.filter { it.extension == "part" && it.lastModified() < cutoff }.forEach { it.delete() }
        imageBytes = total
        return removed
    }

    @Synchronized fun invalidate(key: String, revision: String) {
        if (read(key).asset?.revision == revision) check(File(root, "$key.properties").delete())
    }
}
