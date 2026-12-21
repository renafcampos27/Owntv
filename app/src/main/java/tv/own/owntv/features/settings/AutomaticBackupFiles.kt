package tv.own.owntv.features.settings

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import tv.own.owntv.core.backup.BackupContainer
import tv.own.owntv.core.backup.BackupManager

/** Recover interrupted exports and rotate only files created by automatic backup. */
internal object AutomaticBackupFiles {
    private val ownedName = Regex("owntv-auto-[0-9]+-[0-9a-f-]{36}\\.own")
    private val stageName = Regex("\\.owntv-auto-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})")

    /**
     * The final file inside a stage was already written atomically by the exporter. Keep it
     * encrypted and make it discoverable as a separate recovery copy, outside normal rotation.
     */
    fun recoverInterrupted(folder: File) {
        for (stage in folder.listFiles().orEmpty()) {
            val stageId = stageName.matchEntire(stage.name)?.groupValues?.get(1) ?: continue
            if (!Files.isDirectory(stage.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            val backup = File(stage, BackupManager.BACKUP_FILENAME)
            if (Files.isRegularFile(backup.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                BackupContainer.probe(backup) == BackupContainer.Kind.ENCRYPTED_CONTAINER
            ) {
                val recovered = File(folder, "owntv-recovered-$stageId.own")
                // Same-volume move, without replacing an earlier recovered copy.
                runCatching { Files.move(backup.toPath(), recovered.toPath()) }
            }
            stage.delete() // Removes only an empty directory, preserving unknown or incomplete files.
        }
    }

    fun rotateAfterPublish(published: File) {
        if (!published.isFile || !ownedName.matches(published.name)) return
        // The wall clock can move backwards. Always retain the file this export just published.
        published.parentFile?.listFiles()?.filter { it.name != published.name && ownedName.matches(it.name) && it.isFile }
            ?.sortedByDescending { it.name.substringAfter("owntv-auto-").substringBefore('-').toLongOrNull() ?: 0L }
            ?.drop(2)?.forEach { it.delete() }
    }
}
