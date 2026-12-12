// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupArchiveTest {

    private val sample = BackupData(
        profile = BackupProfile("Alex", "Sam", "2027-04-17"),
        settings = BackupSettings(theme = "Dark"),
        categories = listOf(BackupCategory("other", "Other", -7829368, "📌")),
        events = listOf(
            BackupEvent(
                id = "e1",
                title = "Ceremony",
                start = "2027-04-17T15:00",
                end = "2027-04-17T15:30",
                categoryId = "other",
                reminderMinutesBefore = 30
            )
        ),
        vendors = listOf(BackupVendor(id = "v1", name = "Florist", emoji = "💐", textable = true)),
        checklists = listOf(BackupChecklist("c1", "Packing")),
        checklistItems = listOf(BackupChecklistItem("i1", "c1", "Rings", checked = true)),
        checklistDates = listOf(BackupChecklistDate("c1", "2027-04-16", "08:15", remind = true)),
        eventVendorLinks = listOf(BackupEventVendorLink("e1", "v1")),
        eventChecklistLinks = listOf(BackupEventChecklistLink("e1", "c1")),
        vendorChecklistLinks = listOf(BackupVendorChecklistLink("v1", "c1"))
    )

    private fun write(code: String?): ByteArray = ByteArrayOutputStream().also {
        BackupArchive.write(it, sample, "0.3.0", "2026-12-06T15:30:00Z", code, iterations = 1_000)
    }.toByteArray()

    private fun entryNames(zip: ByteArray): List<String> =
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            generateSequence { input.nextEntry }.map { it.name }.toList()
        }

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                entries.forEach { (name, text) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun assertProblem(expected: RestoreProblem, block: () -> Unit) {
        try {
            block()
            fail("Expected $expected")
        } catch (e: RestoreException) {
            assertEquals(expected, e.problem)
        }
    }

    @Test
    fun unencrypted_roundTrip() {
        val file = write(code = null)
        assertEquals(listOf("manifest.json", "data.json"), entryNames(file))

        val opened = BackupArchive.read(ByteArrayInputStream(file))
        assertFalse(opened.isEncrypted)
        assertEquals("0.3.0", opened.manifest.appVersion)
        assertEquals(sample, opened.decode(null))
    }

    @Test
    fun encrypted_roundTrip() {
        val code = BackupCrypto.generateRecoveryCode()
        val file = write(code)
        assertEquals(listOf("manifest.json", "data.json.enc"), entryNames(file))

        val opened = BackupArchive.read(ByteArrayInputStream(file))
        assertTrue(opened.isEncrypted)
        assertEquals(sample, opened.decode(BackupCrypto.formatRecoveryCode(code)))
    }

    @Test
    fun cloud_roundTripWithTheAccountKey() {
        val key = ByteArray(32) { it.toByte() }
        val file = ByteArrayOutputStream().also {
            BackupArchive.write(it, sample, "0.3.0", "2026-12-06T15:30:00Z", recoveryCode = null, accountKey = key)
        }.toByteArray()
        assertEquals(listOf("manifest.json", "data.json.enc"), entryNames(file))

        val opened = BackupArchive.read(ByteArrayInputStream(file))
        assertTrue(opened.isEncrypted)
        assertTrue(opened.needsAccountKey)
        assertEquals(BackupEncryption.KDF_ACCOUNT_KEY, opened.manifest.encryption!!.kdf)
        assertEquals(sample, opened.decode(recoveryCode = null, accountKey = key))
    }

    @Test
    fun cloud_wrongOrMissingKey_isAnotherAccount() {
        val file = ByteArrayOutputStream().also {
            BackupArchive.write(it, sample, "0.3.0", "2026-12-06T15:30:00Z", recoveryCode = "ignored", accountKey = ByteArray(32))
        }.toByteArray()
        val opened = BackupArchive.read(ByteArrayInputStream(file))
        assertProblem(RestoreProblem.WrongAccount) { opened.decode(null) }
        assertProblem(RestoreProblem.WrongAccount) { opened.decode(null, ByteArray(32) { 1 }) }
        // A recovery code doesn't open a cloud backup.
        assertProblem(RestoreProblem.WrongAccount) { opened.decode(BackupCrypto.generateRecoveryCode()) }
    }

    @Test
    fun encrypted_wrongOrMissingCode() {
        val opened = BackupArchive.read(ByteArrayInputStream(write(BackupCrypto.generateRecoveryCode())))
        assertProblem(RestoreProblem.WrongRecoveryCode) { opened.decode(null) }
        assertProblem(RestoreProblem.WrongRecoveryCode) { opened.decode(BackupCrypto.generateRecoveryCode()) }
    }

    @Test
    fun notAZip_isNotABackup() {
        assertProblem(RestoreProblem.NotABackup) {
            BackupArchive.read(ByteArrayInputStream("just some text".toByteArray()))
        }
    }

    @Test
    fun zipWithoutManifest_isNotABackup() {
        assertProblem(RestoreProblem.NotABackup) {
            BackupArchive.read(ByteArrayInputStream(zipOf("photo.jpg" to "...")))
        }
    }

    @Test
    fun otherFormat_isNotABackup() {
        val zip = zipOf("manifest.json" to """{"format":"something-else","version":1,"createdAt":"","appVersion":""}""")
        assertProblem(RestoreProblem.NotABackup) { BackupArchive.read(ByteArrayInputStream(zip)) }
    }

    @Test
    fun newerVersion_isRefused() {
        val zip = zipOf(
            "manifest.json" to """{"format":"rockgel-backup","version":99,"createdAt":"","appVersion":"9.0"}""",
            "data.json" to "{}"
        )
        assertProblem(RestoreProblem.NewerVersion) { BackupArchive.read(ByteArrayInputStream(zip)) }
    }

    @Test
    fun missingOrBrokenData_isDamaged() {
        val manifest = """{"format":"rockgel-backup","version":1,"createdAt":"","appVersion":""}"""
        assertProblem(RestoreProblem.Damaged) {
            BackupArchive.read(ByteArrayInputStream(zipOf("manifest.json" to manifest)))
        }
        val opened = BackupArchive.read(
            ByteArrayInputStream(zipOf("manifest.json" to manifest, "data.json" to "{ not json"))
        )
        assertProblem(RestoreProblem.Damaged) { opened.decode(null) }
    }

    @Test
    fun unknownFields_areIgnored() {
        val zip = zipOf(
            "manifest.json" to """{"format":"rockgel-backup","version":1,"createdAt":"","appVersion":"","extra":true}""",
            "data.json" to """{"profile":{"partnerOneName":"Alex","future":"x"},"futureList":[]}"""
        )
        val data = BackupArchive.read(ByteArrayInputStream(zip)).decode(null)
        assertEquals("Alex", data.profile.yourName)
        assertEquals(emptyList<BackupEvent>(), data.events)
    }
}
