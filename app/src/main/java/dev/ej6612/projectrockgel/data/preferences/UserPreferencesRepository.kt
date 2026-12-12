// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ej6612.projectrockgel.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.time.LocalDate

/*
 * Small key-value settings that don't belong in Room: the couple's profile
 * and app preferences such as the theme and backup settings.
 *
 * Stored with Jetpack DataStore in the app's private storage
 * (files/datastore/user_preferences.preferences_pb), so nothing leaves the
 * device (SRS R14.2).
 */

// DataStore requires exactly one instance per file, so it is created once
// here, as an extension on Context, and shared by the whole app.
private val Context.userPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "user_preferences"
)

/**
 * The couple's basic information (SRS R2.1 and R2.5), as seen from this
 * phone: its owner is "you".
 *
 * @property yourName the name of the person using this phone.
 * @property partnerName the other person's name.
 * @property weddingDate the wedding day, or null if not set yet.
 */
data class UserProfile(
    val yourName: String = "",
    val partnerName: String = "",
    val weddingDate: LocalDate? = null
) {
    // True once all the required information has been filled in.
    val isComplete: Boolean
        get() = yourName.isNotBlank() &&
                partnerName.isNotBlank() &&
                weddingDate != null

    /**
     * True once the required information is filled in. [nameOnly] for a
     * coordinator or viewer in a wedding team, who only gives their own
     * name: the couple's names and the date are the team's (SRS R11.2c).
     */
    fun isCompleteFor(nameOnly: Boolean): Boolean =
        if (nameOnly) yourName.isNotBlank() else isComplete
}

/** How often automatic backups run (SRS R10.6b). */
enum class AutoBackupFrequency { Off, Daily, Weekly }

/**
 * Backup settings (SRS R10.5, R10.6).
 *
 * @property encrypt whether new backups are encrypted with the recovery code.
 *   On unless the user turns it off.
 * @property autoBackupFolder the folder automatic backups go to, as a
 *   Storage Access Framework tree URI; null if none was chosen.
 * @property lastAutoBackupAt when the last automatic backup finished, ISO-8601 in UTC.
 * @property lastAutoBackupFailed true if the most recent automatic backup failed.
 * @property cloudBackupOn cloud backup to the account's server (SRS R11.7a):
 *   off unless the user turns it on. While off, the app never contacts the
 *   server for backups by itself.
 * @property cloudBackupFrequency how often automatic cloud backups run;
 *   Off means only when the user taps Back up now.
 * @property lastCloudBackupAt when the last cloud backup finished, ISO-8601 in UTC.
 * @property lastCloudBackupFailed true if the most recent automatic cloud backup failed.
 */
data class BackupPreferences(
    val encrypt: Boolean = true,
    val autoBackupFolder: String? = null,
    val autoBackupFrequency: AutoBackupFrequency = AutoBackupFrequency.Off,
    val lastAutoBackupAt: String? = null,
    val lastAutoBackupFailed: Boolean = false,
    val cloudBackupOn: Boolean = false,
    val cloudBackupFrequency: AutoBackupFrequency = AutoBackupFrequency.Daily,
    val lastCloudBackupAt: String? = null,
    val lastCloudBackupFailed: Boolean = false
)

/**
 * Reads and writes the profile and app settings.
 *
 * Get the shared instance with [UserPreferencesRepository.getInstance].
 * Values are exposed as Flows, so screens update automatically on any change.
 */
class UserPreferencesRepository private constructor(
    private val dataStore: DataStore<Preferences>
) {

    // Every value DataStore keeps for us, by name. Renaming a key loses the
    // value previously saved under the old name, so treat these as permanent.
    private object Keys {
        // Saved as "partner one" and "partner two" before the app asked for
        // "your name" and "your partner's name"; partner one is now you.
        val YOUR_NAME = stringPreferencesKey("partner_one_name")
        val PARTNER_NAME = stringPreferencesKey("partner_two_name")

        // Saved as an ISO-8601 string, e.g. "2027-04-17".
        val WEDDING_DATE = stringPreferencesKey("wedding_date")

        // OLD: the wedding could once span several days, saved as a set of
        // ISO strings. Only read, to carry the earliest day over to
        // WEDDING_DATE; removed the next time the profile is saved.
        val LEGACY_WEDDING_DATES = stringSetPreferencesKey("wedding_dates")

        // Saved as the ThemeMode name, e.g. "Dark".
        val THEME_MODE = stringPreferencesKey("theme_mode")

        // The wedding colours (SRS S6.1), as JSON (see WeddingColourCodec),
        // and the one chosen as the app's accent (S6.2), as ARGB.
        val WEDDING_COLOURS = stringPreferencesKey("wedding_colours")
        val ACCENT_COLOUR = intPreferencesKey("accent_colour")

        // When the wedding date was last changed, here or on the partner's
        // phone, in milliseconds since 1970. Partner sync keeps the newer date.
        // (The names aren't timed: each phone owns its user's name.)
        val WEDDING_DATE_UPDATED_AT = longPreferencesKey("wedding_date_updated_at")

        // Backups (SRS R10.5, R10.6). See BackupPreferences.
        val BACKUP_ENCRYPT = booleanPreferencesKey("backup_encrypt")
        val AUTO_BACKUP_FOLDER = stringPreferencesKey("auto_backup_folder")
        // Saved as the AutoBackupFrequency name, e.g. "Weekly".
        val AUTO_BACKUP_FREQUENCY = stringPreferencesKey("auto_backup_frequency")
        val LAST_AUTO_BACKUP_AT = stringPreferencesKey("last_auto_backup_at")
        val LAST_AUTO_BACKUP_FAILED = booleanPreferencesKey("last_auto_backup_failed")
        // Cloud backups (SRS R11.7).
        val CLOUD_BACKUP_ON = booleanPreferencesKey("cloud_backup_on")
        val CLOUD_BACKUP_FREQUENCY = stringPreferencesKey("cloud_backup_frequency")
        val LAST_CLOUD_BACKUP_AT = stringPreferencesKey("last_cloud_backup_at")
        val LAST_CLOUD_BACKUP_FAILED = booleanPreferencesKey("last_cloud_backup_failed")

        // Whether a phone in an online wedding team also syncs over local Wi-Fi (SRS R13).
        val WIFI_SYNC_WITH_TEAM = booleanPreferencesKey("wifi_sync_with_team")
    }

    // If the file can't be read (e.g. it is corrupted), fall back to defaults
    // instead of crashing. Any other error is a real bug, so let it through.
    private val preferences: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    /** The couple's profile. Empty values mean the user has not set them yet. */
    val profile: Flow<UserProfile> = preferences
        .map(::readProfile)
        // Only emit when the profile changes, not when the theme changes.
        .distinctUntilChanged()

    /** The chosen app theme (SRS R2.5d). Defaults to following the system. */
    val themeMode: Flow<ThemeMode> = preferences
        .map { prefs ->
            val savedName = prefs[Keys.THEME_MODE]
            ThemeMode.entries.firstOrNull { it.name == savedName } ?: ThemeMode.System
        }
        .distinctUntilChanged()

    /** The couple's wedding colours (SRS S6.1), in the order they were added. */
    val weddingColours: Flow<List<WeddingColour>> = preferences
        .map { prefs -> WeddingColourCodec.decode(prefs[Keys.WEDDING_COLOURS]) }
        .distinctUntilChanged()

    /**
     * The app's accent colour (SRS S6.2), as ARGB: one of the wedding
     * colours, or null for the usual colours.
     */
    val accentColour: Flow<Int?> = preferences
        .map(::readAccent)
        .distinctUntilChanged()

    // Only a colour that is still in the list counts.
    private fun readAccent(prefs: Preferences): Int? {
        val accent = prefs[Keys.ACCENT_COLOUR] ?: return null
        return accent.takeIf { saved -> WeddingColourCodec.decode(prefs[Keys.WEDDING_COLOURS]).any { it.color == saved } }
    }

    /**
     * Adds a wedding colour at the end. Refused, returning false, when
     * [WeddingColour.MAX] are already saved (SRS S6.1).
     */
    suspend fun addWeddingColour(colour: WeddingColour): Boolean {
        var added = false
        dataStore.edit { prefs ->
            val colours = WeddingColourCodec.decode(prefs[Keys.WEDDING_COLOURS])
            if (colours.size < WeddingColour.MAX) {
                prefs[Keys.WEDDING_COLOURS] = WeddingColourCodec.encode(colours + colour)
                added = true
            }
        }
        return added
    }

    /** Changes the wedding colour at [index]. If it was the accent, the accent follows it. */
    suspend fun updateWeddingColour(index: Int, colour: WeddingColour) {
        dataStore.edit { prefs ->
            val colours = WeddingColourCodec.decode(prefs[Keys.WEDDING_COLOURS])
            val old = colours.getOrNull(index) ?: return@edit
            prefs[Keys.WEDDING_COLOURS] = WeddingColourCodec.encode(colours.toMutableList().also { it[index] = colour })
            if (prefs[Keys.ACCENT_COLOUR] == old.color) prefs[Keys.ACCENT_COLOUR] = colour.color
        }
    }

    /** Removes the wedding colour at [index]; if it was the accent, the usual colours come back. */
    suspend fun removeWeddingColour(index: Int) {
        dataStore.edit { prefs ->
            val colours = WeddingColourCodec.decode(prefs[Keys.WEDDING_COLOURS])
            if (index !in colours.indices) return@edit
            val left = colours.toMutableList().also { it.removeAt(index) }
            prefs[Keys.WEDDING_COLOURS] = WeddingColourCodec.encode(left)
            val accent = prefs[Keys.ACCENT_COLOUR]
            if (accent != null && left.none { it.color == accent }) prefs.remove(Keys.ACCENT_COLOUR)
        }
    }

    /** Makes [color], one of the wedding colours, the app's accent (SRS S6.2); null for the usual colours. */
    suspend fun setAccentColour(color: Int?) {
        dataStore.edit { prefs ->
            if (color == null) prefs.remove(Keys.ACCENT_COLOUR) else prefs[Keys.ACCENT_COLOUR] = color
        }
    }

    /** Replaces the wedding colours and the accent, as a restore does (SRS R10.2). */
    suspend fun replaceWeddingColours(colours: List<WeddingColour>, accent: Int?) {
        dataStore.edit { prefs ->
            val kept = colours.take(WeddingColour.MAX)
            prefs[Keys.WEDDING_COLOURS] = WeddingColourCodec.encode(kept)
            if (accent != null && kept.any { it.color == accent }) prefs[Keys.ACCENT_COLOUR] = accent
            else prefs.remove(Keys.ACCENT_COLOUR)
        }
    }

    /** Backup settings (SRS R10.5, R10.6). */
    val backupPreferences: Flow<BackupPreferences> = preferences
        .map { prefs ->
            val frequencyName = prefs[Keys.AUTO_BACKUP_FREQUENCY]
            BackupPreferences(
                encrypt = prefs[Keys.BACKUP_ENCRYPT] ?: true,
                autoBackupFolder = prefs[Keys.AUTO_BACKUP_FOLDER],
                autoBackupFrequency = AutoBackupFrequency.entries
                    .firstOrNull { it.name == frequencyName } ?: AutoBackupFrequency.Off,
                lastAutoBackupAt = prefs[Keys.LAST_AUTO_BACKUP_AT],
                lastAutoBackupFailed = prefs[Keys.LAST_AUTO_BACKUP_FAILED] ?: false,
                cloudBackupOn = prefs[Keys.CLOUD_BACKUP_ON] ?: false,
                cloudBackupFrequency = AutoBackupFrequency.entries
                    .firstOrNull { it.name == prefs[Keys.CLOUD_BACKUP_FREQUENCY] } ?: AutoBackupFrequency.Daily,
                lastCloudBackupAt = prefs[Keys.LAST_CLOUD_BACKUP_AT],
                lastCloudBackupFailed = prefs[Keys.LAST_CLOUD_BACKUP_FAILED] ?: false
            )
        }
        .distinctUntilChanged()

    /**
     * Whether a phone in an online wedding team also shows Wi-Fi sync with
     * the partner's phone (SRS R13): off until the user turns it on.
     */
    val wifiSyncWithTeam: Flow<Boolean> = preferences
        .map { prefs -> prefs[Keys.WIFI_SYNC_WITH_TEAM] ?: false }
        .distinctUntilChanged()

    suspend fun setWifiSyncWithTeam(on: Boolean) {
        dataStore.edit { prefs -> prefs[Keys.WIFI_SYNC_WITH_TEAM] = on }
    }

    /**
     * The profile and when its wedding date last changed (0 if it never
     * has), for partner sync. Read together, so they always match.
     */
    val timedProfile: Flow<Pair<UserProfile, Long>> = preferences
        .map { prefs -> readProfile(prefs) to (prefs[Keys.WEDDING_DATE_UPDATED_AT] ?: 0L) }
        .distinctUntilChanged()

    /** Saves the whole profile, replacing what was there before. */
    suspend fun updateProfile(profile: UserProfile) {
        dataStore.edit { prefs ->
            if (readProfile(prefs).weddingDate != profile.weddingDate) {
                // Later than the last change, even if the clock went
                // backwards, so this edit counts as the newest.
                val previous = prefs[Keys.WEDDING_DATE_UPDATED_AT] ?: 0L
                prefs[Keys.WEDDING_DATE_UPDATED_AT] = maxOf(System.currentTimeMillis(), previous + 1)
            }
            writeProfile(prefs, profile)
        }
    }

    /** Saves only the user's own name (a coordinator or viewer in a wedding team). */
    suspend fun setYourName(name: String) {
        dataStore.edit { prefs -> prefs[Keys.YOUR_NAME] = name.trim() }
    }

    /**
     * Saves the partner's wedding date, from partner sync, if it changed
     * more recently than this phone's. Keeps the partner's time, so both
     * phones agree.
     */
    suspend fun applySyncedWeddingDate(date: LocalDate, updatedAt: Long) {
        dataStore.edit { prefs ->
            if (updatedAt > (prefs[Keys.WEDDING_DATE_UPDATED_AT] ?: 0L)) {
                prefs[Keys.WEDDING_DATE_UPDATED_AT] = updatedAt
                writeProfile(prefs, readProfile(prefs).copy(weddingDate = date))
            }
        }
    }

    /**
     * Saves the partner's name as their own phone has it, from pairing or
     * partner sync. While paired it replaces what was typed here: each
     * person sets their own name. Ignored if empty.
     */
    suspend fun applyPartnersOwnName(name: String) {
        if (name.isBlank()) return
        dataStore.edit { prefs -> prefs[Keys.PARTNER_NAME] = name.trim() }
    }

    private fun writeProfile(prefs: MutablePreferences, profile: UserProfile) {
        prefs[Keys.YOUR_NAME] = profile.yourName.trim()
        prefs[Keys.PARTNER_NAME] = profile.partnerName.trim()
        val weddingDate = profile.weddingDate
        if (weddingDate != null) {
            prefs[Keys.WEDDING_DATE] = weddingDate.toString()
        } else {
            prefs.remove(Keys.WEDDING_DATE)
        }
        prefs.remove(Keys.LEGACY_WEDDING_DATES)
    }

    private fun readProfile(prefs: Preferences) = UserProfile(
        yourName = prefs[Keys.YOUR_NAME].orEmpty(),
        partnerName = prefs[Keys.PARTNER_NAME].orEmpty(),
        weddingDate = prefs[Keys.WEDDING_DATE]?.let(::parseDateOrNull)
            // Older versions: the earliest of the saved wedding days.
            ?: prefs[Keys.LEGACY_WEDDING_DATES].orEmpty()
                .mapNotNull(::parseDateOrNull)
                .minOrNull()
    )

    /** Saves the chosen app theme. */
    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }

    /** Turns backup encryption on or off. */
    suspend fun setBackupEncrypt(encrypt: Boolean) {
        dataStore.edit { prefs -> prefs[Keys.BACKUP_ENCRYPT] = encrypt }
    }

    /** Sets the automatic backup folder (a tree URI), or clears it with null. */
    suspend fun setAutoBackupFolder(folderUri: String?) {
        dataStore.edit { prefs ->
            if (folderUri != null) prefs[Keys.AUTO_BACKUP_FOLDER] = folderUri
            else prefs.remove(Keys.AUTO_BACKUP_FOLDER)
        }
    }

    suspend fun setAutoBackupFrequency(frequency: AutoBackupFrequency) {
        dataStore.edit { prefs -> prefs[Keys.AUTO_BACKUP_FREQUENCY] = frequency.name }
    }

    /** Turns cloud backup on or off (SRS R11.7a). */
    suspend fun setCloudBackupOn(on: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.CLOUD_BACKUP_ON] = on
            if (!on) prefs.remove(Keys.LAST_CLOUD_BACKUP_FAILED)
        }
    }

    suspend fun setCloudBackupFrequency(frequency: AutoBackupFrequency) {
        dataStore.edit { prefs -> prefs[Keys.CLOUD_BACKUP_FREQUENCY] = frequency.name }
    }

    /** Forgets when the latest cloud backup was: it was another account's, now signed out. */
    suspend fun clearCloudBackupRecord() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.LAST_CLOUD_BACKUP_AT)
            prefs.remove(Keys.LAST_CLOUD_BACKUP_FAILED)
        }
    }

    /** Records how the latest cloud backup went: when it finished, or null if it failed. */
    suspend fun recordCloudBackup(succeededAt: String?) {
        dataStore.edit { prefs ->
            if (succeededAt != null) {
                prefs[Keys.LAST_CLOUD_BACKUP_AT] = succeededAt
                prefs[Keys.LAST_CLOUD_BACKUP_FAILED] = false
            } else {
                prefs[Keys.LAST_CLOUD_BACKUP_FAILED] = true
            }
        }
    }

    /** Records how the latest automatic backup went. */
    suspend fun recordAutoBackup(succeededAt: String?) {
        dataStore.edit { prefs ->
            if (succeededAt != null) {
                prefs[Keys.LAST_AUTO_BACKUP_AT] = succeededAt
                prefs[Keys.LAST_AUTO_BACKUP_FAILED] = false
            } else {
                prefs[Keys.LAST_AUTO_BACKUP_FAILED] = true
            }
        }
    }

    // Skips anything that isn't a valid date rather than crash.
    private fun parseDateOrNull(text: String): LocalDate? =
        runCatching { LocalDate.parse(text) }.getOrNull()

    companion object {
        @Volatile
        private var INSTANCE: UserPreferencesRepository? = null

        /** Returns the app-wide repository, creating it on first use. */
        fun getInstance(context: Context): UserPreferencesRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: UserPreferencesRepository(
                    context.applicationContext.userPreferencesDataStore
                ).also { INSTANCE = it }
            }
    }
}
