package com.localkeep.core.vault

import com.localkeep.core.common.Outcome
import com.localkeep.core.crypto.CryptoConstants
import com.localkeep.core.crypto.EnvelopeCrypto
import com.localkeep.core.crypto.KdfParams
import com.localkeep.core.crypto.SecureRandomProvider
import com.localkeep.core.crypto.WrappedDek
import com.localkeep.core.crypto.Zeroizer
import java.io.File
import java.io.IOException
import java.io.SyncFailedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Where [AtomicVaultWriter] can fail, and whether it tells a restore that the vault file had already
 * been replaced (2026-11-14).
 *
 * A restore whose write failed used to leave the session open at every throw point. After the
 * writer's first rename that is wrong: `vault.enc` is gone, [VaultLoader]'s next candidate is the
 * restored `.tmp`, and the open session still holds the pre-restore vault, so the next save wrote it
 * back and silently undid the restore. `restoreVaultFile` now locks on [VaultFileReplacedException];
 * these tests pin that the writer throws it at exactly that point and nowhere earlier, that the
 * loader then really does open the restored bytes, and that ordinary saves still see the raw
 * exception. On a real temporary directory, failing one rename through the writer's `move` seam.
 */
class AtomicVaultWriterReplaceFaultTest {

    private val dir: File = Files.createTempDirectory("vault-writer").toFile()
    private val dek = EnvelopeCrypto.generateDek()

    @AfterTest
    fun cleanUp() {
        Zeroizer.wipe(dek)
        dir.deleteRecursively()
    }

    /** A structurally valid container, distinct on every call, built without an Argon2 run. */
    private fun container(): ByteArray = VaultFileCodec.create(
        dek = dek,
        salt = SecureRandomProvider.nextBytes(CryptoConstants.SALT_LEN),
        kdfParams = KdfParams.DEFAULT,
        wrappedDek = WrappedDek(
            nonce = SecureRandomProvider.nextBytes(CryptoConstants.AEAD_NONCE_LEN),
            ciphertext = SecureRandomProvider.nextBytes(CryptoConstants.KEY_LEN + CryptoConstants.AEAD_TAG_LEN),
        ),
        commitment = EnvelopeCrypto.slotCommitment(dek),
    )

    private fun file(name: String) = File(dir, name)

    private fun loaded(): ByteArray = when (val outcome = VaultLoader.loadFileBytes(dir)) {
        is Outcome.Success -> outcome.value
        is Outcome.Failure -> fail("expected a container, got ${outcome.error}")
    }

    /** The real rename, except the [nth] call (1-based) throws [failure]. */
    private fun failingMove(nth: Int, failure: Exception): (File, File) -> Unit {
        var calls = 0
        return { from, to ->
            calls++
            if (calls == nth) throw failure
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun committedLive(): ByteArray = container().also {
        AtomicVaultWriter.write(dir, it, reportReplace = false)
    }

    @Test
    fun `a temp write that fails is not reported as a replace and leaves vault enc as it was`() {
        val live = committedLive()
        // A directory where the temp file goes makes FileOutputStream throw before a byte is written.
        assertTrue(file(AtomicVaultWriter.TEMP_FILE).mkdir())

        val thrown = assertFailsWith<IOException> {
            AtomicVaultWriter.write(dir, container(), reportReplace = true)
        }

        assertFalse(thrown is VaultFileReplacedException, "nothing was replaced, got $thrown")
        assertContentEquals(live, file(AtomicVaultWriter.VAULT_FILE).readBytes())
        assertContentEquals(live, loaded())
    }

    @Test
    fun `a failed rotation into bak is not reported as a replace and leaves vault enc as it was`() {
        val live = committedLive()

        val thrown = assertFailsWith<IOException> {
            AtomicVaultWriter.write(dir, container(), reportReplace = true, move = failingMove(1, IOException("rotation")))
        }

        assertFalse(thrown is VaultFileReplacedException, "nothing was replaced, got $thrown")
        assertContentEquals(live, file(AtomicVaultWriter.VAULT_FILE).readBytes())
        assertContentEquals(live, loaded())
    }

    /**
     * The point this change is about: `vault.enc` is already `.bak`, the restored bytes are the
     * fsynced `.tmp`, and what the next unlock opens is the restored container, not the old one.
     */
    @Test
    fun `a failure after vault enc was moved aside is reported as a replace and the loader opens the restored bytes`() {
        val live = committedLive()
        val restored = container()
        val cause = IOException("final rename")

        val thrown = assertFailsWith<IOException> {
            AtomicVaultWriter.write(dir, restored, reportReplace = true, move = failingMove(2, cause))
        }

        val replaced = assertIs<VaultFileReplacedException>(thrown)
        assertSame(cause, replaced.cause)
        assertFalse(file(AtomicVaultWriter.VAULT_FILE).exists(), "the fault was after the rotation")
        assertContentEquals(live, file(AtomicVaultWriter.BACKUP_FILE).readBytes())
        assertContentEquals(restored, loaded(), "loadFileBytes must open the restored .tmp, not the old .bak")
        assertContentEquals(restored, VaultLoader.loadCandidates(dir).first(), "unlock's first candidate")
    }

    /**
     * A temp file whose flush failed after every byte was written is a readable container. With no
     * `vault.enc` -- the pre-unlock restore of a vault whose primary is missing -- the loader would
     * open it next, although the writer reported a failure before anything was replaced. A failed
     * write must not leave it behind.
     */
    @Test
    fun `a temp file whose flush failed is removed so the loader cannot open it`() {
        val thrown = assertFailsWith<IOException> {
            AtomicVaultWriter.write(dir, container(), reportReplace = true, sync = { throw SyncFailedException("flush") })
        }

        assertFalse(thrown is VaultFileReplacedException, "nothing was replaced, got $thrown")
        assertFalse(file(AtomicVaultWriter.TEMP_FILE).exists(), "the failed temp file must not survive")
        assertIs<Outcome.Failure>(VaultLoader.loadFileBytes(dir), "with no vault.enc nothing may load")
    }

    /** Ordinary saves keep [AtomicVaultWriter.write]'s contract: the filesystem's own exception. */
    @Test
    fun `an ordinary write that fails at the same point throws the raw exception`() {
        committedLive()
        val cause = IOException("final rename")

        val thrown = assertFailsWith<IOException> {
            AtomicVaultWriter.write(dir, container(), reportReplace = false, move = failingMove(2, cause))
        }

        assertSame(cause, thrown)
    }

    /** The control: the same write with no fault commits and rotates. */
    @Test
    fun `with no fault the write commits and keeps the previous container as bak`() {
        val live = committedLive()
        val restored = container()

        AtomicVaultWriter.write(dir, restored, reportReplace = true)

        assertContentEquals(restored, file(AtomicVaultWriter.VAULT_FILE).readBytes())
        assertContentEquals(live, file(AtomicVaultWriter.BACKUP_FILE).readBytes())
        assertFalse(file(AtomicVaultWriter.TEMP_FILE).exists())
    }
}
