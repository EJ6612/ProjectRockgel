// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.backup

import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.preferences.UserProfile
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.ColourHex
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.WeddingColour
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/*
 * What a backup file holds (SRS R10.1), as described in docs/backup-format.md.
 * Keep the two in step: another app (such as a future iOS version) reads
 * backups by following that document.
 *
 * These classes are separate from the database's own, so the file stays the
 * same when the database changes. Dates and times are ISO-8601 text, e.g.
 * "2027-04-17", "15:30" and "2027-04-17T15:30".
 */

/** The only value allowed in [BackupManifest.format]. */
const val BACKUP_FORMAT_NAME = "rockgel-backup"

/**
 * The newest format version this app writes and reads. Raise it when the
 * format changes in a way older apps can't read, and keep reading the old ones.
 */
const val BACKUP_FORMAT_VERSION = 1

/** manifest.json: what the file is, and how its data is stored. */
@Serializable
data class BackupManifest(
    val format: String = BACKUP_FORMAT_NAME,
    val version: Int = BACKUP_FORMAT_VERSION,
    /** When the backup was made, in UTC, e.g. "2026-12-06T15:30:00Z". */
    val createdAt: String,
    /** The app version that made it, e.g. "0.3.0". For troubleshooting only. */
    val appVersion: String,
    /** How data.json.enc is encrypted, or null if the data is in data.json. */
    val encryption: BackupEncryption? = null
)

/**
 * How the data is encrypted. See docs/backup-format.md.
 *
 * [kdf] is [KDF_PBKDF2_SHA256] for a recovery code, with [iterations] and
 * [salt]; or [KDF_ACCOUNT_KEY] for a cloud backup, encrypted with the
 * account's backup key itself, which needs neither (SRS R11.7h).
 */
@Serializable
data class BackupEncryption(
    val cipher: String = CIPHER_AES_256_GCM,
    val kdf: String = KDF_PBKDF2_SHA256,
    val iterations: Int = 0,
    /** Base64 (standard alphabet, with padding); empty for [KDF_ACCOUNT_KEY]. */
    val salt: String = ""
) {
    val usesAccountKey: Boolean get() = kdf == KDF_ACCOUNT_KEY

    companion object {
        const val CIPHER_AES_256_GCM = "AES-256-GCM"
        const val KDF_PBKDF2_SHA256 = "PBKDF2-HMAC-SHA256"
        /** No derivation: the key is the account's 32-byte backup key, from its keyring. */
        const val KDF_ACCOUNT_KEY = "account-backup-key"
    }
}

/** data.json: everything in the app. */
@Serializable
data class BackupData(
    val profile: BackupProfile,
    val settings: BackupSettings = BackupSettings(),
    val categories: List<BackupCategory> = emptyList(),
    val events: List<BackupEvent> = emptyList(),
    val vendors: List<BackupVendor> = emptyList(),
    val checklists: List<BackupChecklist> = emptyList(),
    val checklistItems: List<BackupChecklistItem> = emptyList(),
    val checklistDates: List<BackupChecklistDate> = emptyList(),
    val eventVendorLinks: List<BackupEventVendorLink> = emptyList(),
    val eventChecklistLinks: List<BackupEventChecklistLink> = emptyList(),
    val vendorChecklistLinks: List<BackupVendorChecklistLink> = emptyList(),
    val weddingColours: List<BackupWeddingColour> = emptyList()
)

/**
 * @property yourName the name of the person whose phone made it. Saved as
 *   "partnerOneName", its name before the app asked for "your name".
 * @property partnerName the other person's name ("partnerTwoName").
 */
@Serializable
data class BackupProfile(
    @SerialName("partnerOneName") val yourName: String = "",
    @SerialName("partnerTwoName") val partnerName: String = "",
    val weddingDate: String? = null
)

/**
 * This phone's own settings, which aren't synced.
 *
 * @property theme "Light", "Dark" or "System".
 * @property accentColourId the ID of the wedding colour chosen as the
 *   app's accent (SRS S6.2); null for the usual colours.
 */
@Serializable
data class BackupSettings(
    val theme: String = "System",
    val accentColourId: String? = null
)

/**
 * A wedding colour (SRS S6.1).
 *
 * @property color "#RRGGBB".
 * @property position the list's order: increasing, ties by ID.
 */
@Serializable
data class BackupWeddingColour(
    val id: String,
    val color: String,
    val name: String = "",
    val position: Long = 0
)

@Serializable
data class BackupCategory(
    val id: String,
    val name: String,
    /** ARGB as a signed 32-bit number, e.g. -1544302 for 0xFFE86F92. */
    val color: Int,
    val emoji: String
)

@Serializable
data class BackupEvent(
    val id: String,
    val title: String,
    val start: String,
    val end: String,
    val categoryId: String,
    val reminderMinutesBefore: Int? = null,
    val customReminderAt: String? = null,
    val location: String = "",
    val notes: String = ""
)

@Serializable
data class BackupVendor(
    val id: String,
    val name: String,
    val emoji: String,
    val phone: String = "",
    val textable: Boolean = false,
    val email: String = "",
    val address: String = "",
    val notes: String = ""
)

@Serializable
data class BackupChecklist(val id: String, val title: String)

@Serializable
data class BackupChecklistItem(
    val id: String,
    val checklistId: String,
    val title: String,
    val checked: Boolean = false,
    val position: Int = 0
)

@Serializable
data class BackupChecklistDate(
    val checklistId: String,
    val date: String,
    val time: String? = null,
    val remind: Boolean = false
)

@Serializable
data class BackupEventVendorLink(val eventId: String, val vendorId: String)

@Serializable
data class BackupEventChecklistLink(val eventId: String, val checklistId: String)

@Serializable
data class BackupVendorChecklistLink(val vendorId: String, val checklistId: String)

// ---- Converting to and from the app's own classes ----
// Reading a date or time that isn't valid ISO text throws, which the
// restore reports as a damaged backup.

fun UserProfile.toBackup() = BackupProfile(
    yourName = yourName,
    partnerName = partnerName,
    weddingDate = weddingDate?.toString()
)

fun BackupProfile.toProfile() = UserProfile(
    yourName = yourName,
    partnerName = partnerName,
    weddingDate = weddingDate?.let(LocalDate::parse)
)

fun Category.toBackup() = BackupCategory(id, name, color, emoji)

fun WeddingColour.toBackup() = BackupWeddingColour(id = id, color = hex, name = name, position = position)

/** @throws IllegalArgumentException if the colour isn't "#RRGGBB" (or "#RGB"). */
fun BackupWeddingColour.toWeddingColour() = WeddingColour(
    id = id,
    color = requireNotNull(ColourHex.parse(color)) { "Not a colour: $color" },
    name = name.take(WeddingColour.MAX_NAME_LENGTH),
    position = position
)
fun BackupCategory.toCategory() = Category(id = id, name = name, color = color, emoji = emoji)

fun Event.toBackup() = BackupEvent(
    id = id,
    title = title,
    start = start.toString(),
    end = end.toString(),
    categoryId = categoryId,
    reminderMinutesBefore = reminderMinutesBefore,
    customReminderAt = customReminderAt?.toString(),
    location = location,
    notes = notes
)

fun BackupEvent.toEvent() = Event(
    id = id,
    title = title,
    start = LocalDateTime.parse(start),
    end = LocalDateTime.parse(end),
    categoryId = categoryId,
    reminderMinutesBefore = reminderMinutesBefore,
    customReminderAt = customReminderAt?.let(LocalDateTime::parse),
    location = location,
    notes = notes
)

fun Vendor.toBackup() = BackupVendor(id, name, emoji, phone, textable, email, address, notes)
fun BackupVendor.toVendor() = Vendor(
    id = id,
    name = name,
    emoji = emoji,
    phone = phone,
    textable = textable,
    email = email,
    address = address,
    notes = notes
)

fun Checklist.toBackup() = BackupChecklist(id, title)
fun BackupChecklist.toChecklist() = Checklist(id = id, title = title)

fun ChecklistItem.toBackup() = BackupChecklistItem(id, parentId, title, checked, position)
fun BackupChecklistItem.toItem() = ChecklistItem(
    id = id,
    title = title,
    checked = checked,
    parentId = checklistId,
    position = position
)

fun ChecklistDate.toBackup() = BackupChecklistDate(
    checklistId = checklistId,
    date = date.toString(),
    time = time?.toString(),
    remind = remind
)

fun BackupChecklistDate.toChecklistDate() = ChecklistDate(
    checklistId = checklistId,
    date = LocalDate.parse(date),
    time = time?.let(LocalTime::parse),
    remind = remind
)

fun EventVendorCrossRef.toBackup() = BackupEventVendorLink(eventId, vendorId)
fun BackupEventVendorLink.toCrossRef() = EventVendorCrossRef(eventId, vendorId)

fun EventChecklistCrossRef.toBackup() = BackupEventChecklistLink(eventId, checklistId)
fun BackupEventChecklistLink.toCrossRef() = EventChecklistCrossRef(eventId, checklistId)

fun VendorChecklistCrossRef.toBackup() = BackupVendorChecklistLink(vendor_id, checklist_id)
fun BackupVendorChecklistLink.toCrossRef() = VendorChecklistCrossRef(vendorId, checklistId)
