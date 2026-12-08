package com.localkeep.core.vault

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Regression test: a restore whose write fails after the vault file was replaced must lock the vault
 * (owner's decision, 2026-11-14).
 *
 * `AtomicVaultWriter.write` used to be called with no catch, so every failure left
 * `restoreVaultFile` before `lock()`. After the writer's first rename that left the session holding
 * the pre-restore vault while the disk read as the restored one (the loader's next candidate is the
 * restored `.tmp`; [AtomicVaultWriterReplaceFaultTest] proves it), and the next save wrote the old
 * vault back over it: a restore silently undone. Locking means nothing can save the stale copy and
 * the next unlock reads the disk.
 *
 * The Recovery Kit flag is reconciled on that path exactly as on success, because what the next
 * unlock opens is the restored container and its kit block is the restored one's. And it answers OK,
 * because the restore did take effect: a failure answer told the user the backup could not be
 * restored and then opened it at the next unlock (follow-up, same day). Every caller's success path
 * is then the true one: the "restored" notice after the next unlock, the pre-unlock screen's "Vault
 * restored" with its KDF line refreshed.
 *
 * Asserted against the source rather than a live manager because this module's unit tests have no
 * Android runtime -- same reasoning as [RestoreForgetsStaleRecoveryKitFlagTest]. The writer half is
 * behavioural, in [AtomicVaultWriterReplaceFaultTest].
 */
class RestoreLocksWhenTheWriteFailsAfterReplaceTest {

    private val source = File("src/main/kotlin/com/localkeep/core/vault/VaultLockManager.kt")

    private val body: String
        get() {
            if (!source.isFile) fail("cannot find ${source.absolutePath} -- this test reads the source it guards")
            val declaration = "suspend fun restoreVaultFile(fileBytes: ByteArray): RestoreOutcome"
            val text = source.readText()
            assertTrue(
                declaration in text,
                "cannot find `$declaration` in VaultLockManager.kt -- this test is no longer checking anything",
            )
            return text.substringAfter(declaration).substringBefore("\n    /**")
        }

    /** The text of the first `catch (<binding>: VaultFileReplacedException)` block at or after [from]. */
    private fun replacedCatchAfter(restore: String, from: Int): String {
        val catchAt = Regex("""catch \(\w+: VaultFileReplacedException\) \{""").find(restore, from)
            ?: fail("restoreVaultFile has no `catch (...: VaultFileReplacedException)` after the write")
        var depth = 0
        for (i in catchAt.range.last until restore.length) {
            when (restore[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return restore.substring(catchAt.range.last, i + 1)
            }
        }
        fail("unbalanced braces after the VaultFileReplacedException catch")
    }

    /**
     * What follows the handler: it must fall through to the success path's own reconciliation, lock
     * and `OK`, so every caller does what it does after a restore -- the "restored" notice after the
     * next unlock, the pre-unlock screen's "Vault restored" with a fresh KDF line -- instead of
     * saying the restore failed when the next unlock opens it (2026-11-14, follow-up).
     */
    private fun assertFallsThroughToOk(restore: String, handlerEnd: Int, what: String) {
        val after = restore.substring(handlerEnd)
        val lock = after.indexOf("lock()")
        val ok = after.indexOf("RestoreOutcome.OK")
        assertTrue(lock in 0 until ok, "$what must lock and then answer OK after a post-replace failure")
    }

    @Test
    fun `the whole-file restore locks and reports the restore when the write fails after the file was replaced`() {
        val restore = body
        val write = restore.indexOf("AtomicVaultWriter.writeReportingReplace(context, fileBytes)")
        assertTrue(
            write >= 0,
            "restoreVaultFile must write through writeReportingReplace, or it cannot tell a failure " +
                "before the vault file was replaced from one after it",
        )
        val handler = replacedCatchAfter(restore, write)
        assertTrue(
            "throw" !in handler && "return" !in handler,
            "after a post-replace failure the next unlock opens the restored container; answering " +
                "with a failure tells the user the restore did not happen",
        )
        val handlerEnd = restore.indexOf(handler, write) + handler.length
        assertFallsThroughToOk(restore, handlerEnd, "the whole-file path")
        assertTrue(
            "LocalKeepSettings.forgetRecoveryKitSaved(context)" in restore.substring(handlerEnd),
            "the kit flag must be reconciled against the restored container on this path too",
        )
    }

    @Test
    fun `the decoy splice locks and reports the restore when its write fails after the file was replaced`() {
        val restore = body
        val write = restore.indexOf("AtomicVaultWriter.writeReportingReplace(context, spliced)")
        assertTrue(write >= 0, "the duress branch must write its splice through writeReportingReplace")
        val handler = replacedCatchAfter(restore, write)
        assertTrue("return" !in handler && "throw" !in handler, "a decoy restore that took effect must not answer CORRUPT")
        val handlerEnd = restore.indexOf(handler, write) + handler.length
        val decoyTail = restore.substring(handlerEnd).substringBefore("val realDek")
        assertTrue(
            "lock()" in decoyTail && "RestoreOutcome.OK" in decoyTail && "forgetRecoveryKitSaved" !in decoyTail,
            "the decoy branch must lock and answer OK, and never touch the real vault's kit flag",
        )
    }
}
