package com.localkeep.core.vault

import android.content.Context
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * A write that failed **after** `vault.enc` had been moved aside, thrown only by
 * [AtomicVaultWriter.writeReportingReplace]; [cause] is what the writer actually hit.
 *
 * The writer commits with two renames, `vault.enc` to `.bak` and then `.tmp` to `vault.enc`. A
 * failure before the first leaves the disk exactly as it was. A failure in the second leaves no
 * `vault.enc` at all, and [VaultLoader]'s next candidate is the `.tmp`: the bytes this write was
 * committing. So the disk now reads as the new container while the caller may still hold the old
 * one, and a restore must not leave a session open that the next save would write back over it
 * (2026-11-14). A type rather than a message, so the caller branches on it and nothing parses text.
 * No path in the message: this can become an `AppError` cause.
 */
class VaultFileReplacedException(cause: Throwable) :
    IOException("the vault file was replaced before the write failed", cause)

/** Whole-file atomic writer retaining the prior committed vault as `.bak`. */
object AtomicVaultWriter {
    internal const val VAULT_FILE: String = "vault.enc"
    internal const val TEMP_FILE: String = "vault.enc.tmp"
    internal const val BACKUP_FILE: String = "vault.enc.bak"

    fun write(
        context: Context,
        bytes: ByteArray,
    ) {
        write(context.filesDir, bytes, reportReplace = false)
    }

    /**
     * [write], except that a failure after `vault.enc` was moved aside is thrown as
     * [VaultFileReplacedException]. Used by restore, which must lock in that case. Every other
     * caller keeps [write], whose exceptions are exactly what the filesystem threw.
     */
    fun writeReportingReplace(
        context: Context,
        bytes: ByteArray,
    ) {
        write(context.filesDir, bytes, reportReplace = true)
    }

    /**
     * See the [Context] overloads. Split out so it can be proven without Robolectric; [move] and
     * [sync] are the seams a test uses to fail one rename or the temp file's flush on a real directory.
     */
    @Synchronized
    internal fun write(
        directory: File,
        bytes: ByteArray,
        reportReplace: Boolean,
        move: (File, File) -> Unit = ::atomicMove,
        sync: (FileDescriptor) -> Unit = { it.sync() },
    ) {
        val temporary = File(directory, TEMP_FILE)
        val vault = File(directory, VAULT_FILE)
        val backup = File(directory, BACKUP_FILE)

        // Opening truncates the temp file, so past this line its old contents are gone either way.
        val stream = FileOutputStream(temporary)
        try {
            stream.use {
                it.write(bytes)
                sync(it.fd)
            }
        } catch (e: Exception) {
            // A temp file whose flush failed can still hold every byte, and with no `vault.enc` the
            // loader opens it next -- after this call reported that nothing was replaced. A failed
            // write leaves no temp file behind (2026-11-14). The caller still gets the same exception.
            temporary.delete()
            throw e
        }

        if (vault.exists()) {
            move(vault, backup)
        }
        // From here on `vault.enc` has been moved aside (or never existed), so the loader's first
        // candidate is the `.tmp` this call just fsynced: the disk already reads as the new bytes.
        try {
            move(temporary, vault)
        } catch (e: Exception) {
            if (reportReplace) throw VaultFileReplacedException(e)
            throw e
        }
        syncDirectory(directory)
    }

    private fun atomicMove(from: File, to: File) {
        Files.move(
            from.toPath(),
            to.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun syncDirectory(directory: File) {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use {
                it.force(true)
            }
        } catch (_: IOException) {
            // Some Android filesystems reject directory channels; atomic moves still apply.
        } catch (_: UnsupportedOperationException) {
            // Same best-effort limitation as above.
        }
    }
}
