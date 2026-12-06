package dev.ej6612.projectrockgel.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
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
 * and app preferences such as the theme.
 *
 * Stored with Jetpack DataStore in the app's private storage
 * (files/datastore/user_preferences.preferences_pb), so nothing leaves the
 * device (SRS 8.1, 8.2).
 */

// DataStore requires exactly one instance per file, so it is created once
// here, as an extension on Context, and shared by the whole app.
private val Context.userPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "user_preferences"
)

/**
 * The couple's basic information (SRS 5.2 and 6.1).
 *
 * @property weddingDate the wedding day, or null if not set yet.
 */
data class UserProfile(
    val partnerOneName: String = "",
    val partnerTwoName: String = "",
    val weddingDate: LocalDate? = null
) {
    // True once all the required information has been filled in.
    val isComplete: Boolean
        get() = partnerOneName.isNotBlank() &&
                partnerTwoName.isNotBlank() &&
                weddingDate != null
}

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
        val PARTNER_ONE_NAME = stringPreferencesKey("partner_one_name")
        val PARTNER_TWO_NAME = stringPreferencesKey("partner_two_name")

        // Saved as an ISO-8601 string, e.g. "2027-04-17".
        val WEDDING_DATE = stringPreferencesKey("wedding_date")

        // OLD: the wedding could once span several days, saved as a set of
        // ISO strings. Only read, to carry the earliest day over to
        // WEDDING_DATE; removed the next time the profile is saved.
        val LEGACY_WEDDING_DATES = stringSetPreferencesKey("wedding_dates")

        // Saved as the ThemeMode name, e.g. "Dark".
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    // If the file can't be read (e.g. it is corrupted), fall back to defaults
    // instead of crashing. Any other error is a real bug, so let it through.
    private val preferences: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    /** The couple's profile. Empty values mean the user has not set them yet. */
    val profile: Flow<UserProfile> = preferences
        .map { prefs ->
            UserProfile(
                partnerOneName = prefs[Keys.PARTNER_ONE_NAME].orEmpty(),
                partnerTwoName = prefs[Keys.PARTNER_TWO_NAME].orEmpty(),
                weddingDate = prefs[Keys.WEDDING_DATE]?.let(::parseDateOrNull)
                    // Older versions: the earliest of the saved wedding days.
                    ?: prefs[Keys.LEGACY_WEDDING_DATES].orEmpty()
                        .mapNotNull(::parseDateOrNull)
                        .minOrNull()
            )
        }
        // Only emit when the profile changes, not when the theme changes.
        .distinctUntilChanged()

    /** The chosen app theme (SRS 6.2.1). Defaults to following the system. */
    val themeMode: Flow<ThemeMode> = preferences
        .map { prefs ->
            val savedName = prefs[Keys.THEME_MODE]
            ThemeMode.entries.firstOrNull { it.name == savedName } ?: ThemeMode.System
        }
        .distinctUntilChanged()

    /** Saves the whole profile, replacing what was there before. */
    suspend fun updateProfile(profile: UserProfile) {
        dataStore.edit { prefs ->
            prefs[Keys.PARTNER_ONE_NAME] = profile.partnerOneName.trim()
            prefs[Keys.PARTNER_TWO_NAME] = profile.partnerTwoName.trim()
            val weddingDate = profile.weddingDate
            if (weddingDate != null) {
                prefs[Keys.WEDDING_DATE] = weddingDate.toString()
            } else {
                prefs.remove(Keys.WEDDING_DATE)
            }
            prefs.remove(Keys.LEGACY_WEDDING_DATES)
        }
    }

    /** Saves the chosen app theme. */
    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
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
