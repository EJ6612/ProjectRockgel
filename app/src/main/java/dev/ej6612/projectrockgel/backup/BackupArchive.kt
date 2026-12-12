// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Reads and writes backup files (SRS R10.1, R10.2): a .zip holding
 * manifest.json and either data.json or, when encrypted, data.json.enc.
 * See docs/backup-format.md.
 *
 * Only plain Java and Kotlin, with no Android parts, so it can be unit-tested.
 */
object BackupArchive {

    const val MANIFEST_FILE = "manifest.json"
    const val DATA_FILE = "data.json"
    const val ENCRYPTED_DATA_FILE = "data.json.enc"

    // Limits on what is read, so a damaged or hostile file (such as a "zip
    // bomb" that unpacks to gigabytes) can't use up the phone's memory.
    // A wedding's data is a few hundred kilobytes at most.
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_DATA_BYTES = 32 * 1024 * 1024
    private const val MAX_ENTRIES = 16

    /**
     * How the JSON is written and read. Unknown fields are ignored, so a
     * newer app can add fields without breaking older readers of the same
     * version; defaults are written so other apps see every field.
     */
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
        prettyPrint = false
    }

    /**
     * Writes [data] to [output] as a backup file.
     *
     * @param recoveryCode encrypts the data with this code; null leaves it unencrypted.
     * @param accountKey encrypts the data with the account's backup key instead,
     *   for a cloud backup (SRS R11.7h); [recoveryCode] is then ignored.
     * @param createdAt when the backup was made, ISO-8601 in UTC.
     */
    fun write(
        output: OutputStream,
        data: BackupData,
        appVersion: String,
        createdAt: String,
        recoveryCode: String?,
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
        accountKey: ByteArray? = null
    ) {
        val dataBytes = json.encodeToString(BackupData.serializer(), data).toByteArray(Charsets.UTF_8)

        val encryption: BackupEncryption?
        val payload: ByteArray
        if (accountKey != null) {
            encryption = BackupEncryption(kdf = BackupEncryption.KDF_ACCOUNT_KEY)
            payload = BackupCrypto.encryptWithKey(dataBytes, accountKey)
        } else if (recoveryCode != null) {
            val salt = BackupCrypto.newSalt()
            encryption = BackupEncryption(
                iterations = iterations,
                salt = Base64.getEncoder().encodeToString(salt)
            )
            payload = BackupCrypto.encrypt(dataBytes, recoveryCode, salt, iterations)
        } else {
            encryption = null
            payload = dataBytes
        }

        val manifest = BackupManifest(createdAt = createdAt, appVersion = appVersion, encryption = encryption)

        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_FILE))
            zip.write(json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry(if (encryption != null) ENCRYPTED_DATA_FILE else DATA_FILE))
            zip.write(payload)
            zip.closeEntry()
        }
    }

    /**
     * Reads a backup file, without decrypting it yet.
     *
     * @throws RestoreException if it isn't a backup, is from a newer app, or is damaged.
     */
    fun read(input: InputStream): OpenedBackup {
        var manifestBytes: ByteArray? = null
        var dataBytes: ByteArray? = null
        var encryptedBytes: ByteArray? = null

        try {
            ZipInputStream(input).use { zip ->
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw RestoreException(RestoreProblem.NotABackup)
                    when (entry.name) {
                        MANIFEST_FILE -> manifestBytes = zip.readLimited(MAX_MANIFEST_BYTES)
                        DATA_FILE -> dataBytes = zip.readLimited(MAX_DATA_BYTES)
                        ENCRYPTED_DATA_FILE -> encryptedBytes = zip.readLimited(MAX_DATA_BYTES)
                        // Anything else is skipped, without being unpacked.
                    }
                }
            }
        } catch (e: ZipException) {
            throw RestoreException(RestoreProblem.NotABackup, e)
        } catch (e: IOException) {
            throw RestoreException(RestoreProblem.Damaged, e)
        }

        // Not a zip at all reads as a zip with no files.
        val manifest = manifestBytes
            ?.let { bytes -> runCatching { json.decodeFromString(BackupManifest.serializer(), bytes.decodeToString()) }.getOrNull() }
            ?.takeIf { it.format == BACKUP_FORMAT_NAME }
            ?: throw RestoreException(RestoreProblem.NotABackup)

        if (manifest.version > BACKUP_FORMAT_VERSION) throw RestoreException(RestoreProblem.NewerVersion)

        val encryption = manifest.encryption
        return if (encryption == null) {
            OpenedBackup(manifest, dataBytes ?: throw RestoreException(RestoreProblem.Damaged))
        } else {
            // Only the methods this app knows; a newer one needs a newer app.
            if (encryption.cipher != BackupEncryption.CIPHER_AES_256_GCM ||
                (encryption.kdf != BackupEncryption.KDF_PBKDF2_SHA256 && !encryption.usesAccountKey)
            ) {
                throw RestoreException(RestoreProblem.NewerVersion)
            }
            // Very low or absurdly high round counts mean the file was tampered with.
            if (!encryption.usesAccountKey && encryption.iterations !in 1_000..10_000_000) {
                throw RestoreException(RestoreProblem.Damaged)
            }
            OpenedBackup(manifest, encryptedBytes ?: throw RestoreException(RestoreProblem.Damaged))
        }
    }

    /** Reads the current zip entry, failing if it is larger than [limit] bytes. */
    private fun InputStream.readLimited(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            if (out.size() + count > limit) throw RestoreException(RestoreProblem.Damaged)
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}

/**
 * A backup file that has been read but not yet decrypted.
 *
 * @property manifest what the file says about itself.
 */
class OpenedBackup internal constructor(
    val manifest: BackupManifest,
    private val payload: ByteArray
) {
    /** True if a recovery code, or for a cloud backup the account's backup key, is needed to read it. */
    val isEncrypted: Boolean get() = manifest.encryption != null

    /** True for a cloud backup, encrypted with an account's backup key (SRS R11.7h). */
    val needsAccountKey: Boolean get() = manifest.encryption?.usesAccountKey == true

    /**
     * Decrypts (if needed) and reads the data.
     *
     * @param recoveryCode the code for an encrypted backup; ignored otherwise.
     * @param accountKey the account's backup key, for a cloud backup.
     * @throws RestoreException with [RestoreProblem.WrongRecoveryCode] if the
     *   code is missing or wrong, [RestoreProblem.WrongAccount] if a cloud
     *   backup's key is, or [RestoreProblem.Damaged] if the data can't be read.
     */
    fun decode(recoveryCode: String?, accountKey: ByteArray? = null): BackupData {
        val encryption = manifest.encryption
        val plain = if (encryption == null) {
            payload
        } else if (encryption.usesAccountKey) {
            if (accountKey == null) throw RestoreException(RestoreProblem.WrongAccount)
            try {
                BackupCrypto.decryptWithKey(payload, accountKey)
            } catch (e: WrongRecoveryCodeException) {
                throw RestoreException(RestoreProblem.WrongAccount, e)
            }
        } else {
            if (recoveryCode == null) throw RestoreException(RestoreProblem.WrongRecoveryCode)
            val salt = try {
                Base64.getDecoder().decode(encryption.salt)
            } catch (e: IllegalArgumentException) {
                throw RestoreException(RestoreProblem.Damaged, e)
            }
            try {
                BackupCrypto.decrypt(payload, recoveryCode, salt, encryption.iterations)
            } catch (e: WrongRecoveryCodeException) {
                throw RestoreException(RestoreProblem.WrongRecoveryCode, e)
            }
        }

        return try {
            BackupArchive.json.decodeFromString(BackupData.serializer(), plain.decodeToString())
        } catch (e: SerializationException) {
            throw RestoreException(RestoreProblem.Damaged, e)
        } catch (e: IllegalArgumentException) {
            throw RestoreException(RestoreProblem.Damaged, e)
        }
    }
}

/** Why a backup couldn't be restored (SRS R10.4). */
enum class RestoreProblem {
    /** The file isn't a backup from this app. */
    NotABackup,
    /** Made by a newer version of the app; update the app first. */
    NewerVersion,
    /** The backup is encrypted and the recovery code is missing or wrong. */
    WrongRecoveryCode,
    /**
     * A cloud backup that the signed-in account's backup key doesn't open:
     * another account's, or a file restored without signing in.
     */
    WrongAccount,
    /** The file is a backup but parts of it are missing or broken. */
    Damaged
}

class RestoreException(val problem: RestoreProblem, cause: Throwable? = null) :
    Exception(problem.name, cause)
