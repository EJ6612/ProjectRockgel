// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.data.local.dao.*
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event
import dev.ej6612.projectrockgel.model.WeddingColour
import dev.ej6612.projectrockgel.model.checklists.ChecklistDate
import dev.ej6612.projectrockgel.data.local.sync.SyncMeta
import dev.ej6612.projectrockgel.data.local.sync.SyncState
import dev.ej6612.projectrockgel.data.local.sync.SyncTriggers

@Database(
    entities = [
        Checklist::class,
        ChecklistItem::class,
        Vendor::class,
        VendorChecklistCrossRef::class,
        // Added in version 3 (Calendar feature).
        Category::class,
        Event::class,
        EventVendorCrossRef::class,
        EventChecklistCrossRef::class,
        // Added in version 4 (several dates per checklist); version 5 adds
        // a time and a reminder to each date; version 7 keeps one per checklist.
        ChecklistDate::class,
        // Added in version 9 (partner sync).
        SyncMeta::class,
        SyncState::class,
        // Added in version 11 (wedding colours, SRS S6.1).
        WeddingColour::class
    ],
    // Version 8 adds the starter categories (no table changes).
    // Version 9 adds partner sync's tables and triggers; version 10
    // replaces the triggers (see SyncTriggers). Version 11 adds the
    // wedding colours, which sync like the rest of the plan.
    version = 11,
    exportSchema = false
)
@TypeConverters(DateConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun checklistDao(): ChecklistDao
    abstract fun vendorDao(): VendorDao
    abstract fun eventDao(): EventDao
    abstract fun categoryDao(): CategoryDao
    abstract fun backupDao(): BackupDao
    abstract fun syncDao(): SyncDao
    abstract fun weddingColourDao(): WeddingColourDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                // Check again inside the lock, in case another thread created
                // the database while this one was waiting.
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "checklists_database"
                )
                    .addMigrations(
                        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                        MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
                        MIGRATION_9_10, MIGRATION_10_11
                    )
                    // Fresh installs skip the migrations, so the built-in
                    // "Other" category and the starter categories are also
                    // added when the database is first created.
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            insertOtherCategory(db)
                            insertStarterCategories(db)
                            // After the built-in rows, which both partners
                            // already have, so they aren't sent as changes.
                            SyncTriggers.install(db)
                        }

                        // Repairs sync's setup if anything is missing.
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            SyncTriggers.install(db)
                        }
                    })
                    .build()
                    .also { INSTANCE = it }
            }
        }

        /** Adds the built-in "Other" category if it isn't there yet. */
        private fun insertOtherCategory(db: SupportSQLiteDatabase) {
            val other = Category.OTHER_DEFAULT
            db.execSQL(
                "INSERT OR IGNORE INTO categories (id, name, color, emoji) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(other.id, other.name, other.color, other.emoji)
            )
        }

        /**
         * Adds the starter categories (Category.STARTERS), skipping any whose
         * name the user already uses (ignoring case), e.g. their own "Meal".
         */
        private fun insertStarterCategories(db: SupportSQLiteDatabase) {
            Category.STARTERS.forEach { category ->
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO categories (id, name, color, emoji)
                    SELECT ?, ?, ?, ?
                    WHERE NOT EXISTS (
                        SELECT 1 FROM categories WHERE name = ? COLLATE NOCASE
                    )
                    """.trimIndent(),
                    arrayOf<Any>(
                        category.id, category.name, category.color, category.emoji,
                        category.name
                    )
                )
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS vendors (
                        id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        emoji TEXT NOT NULL,
                        phone TEXT NOT NULL,
                        is_textable INTEGER NOT NULL,
                        email TEXT NOT NULL,
                        address TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS vendor_checklist_cross_ref (
                        vendor_id TEXT NOT NULL,
                        checklist_id TEXT NOT NULL,
                        PRIMARY KEY(vendor_id, checklist_id),
                        FOREIGN KEY(vendor_id)
                            REFERENCES vendors(id)
                            ON DELETE CASCADE,
                        FOREIGN KEY(checklist_id)
                            REFERENCES checklists(id)
                            ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_vendor_checklist_cross_ref_checklist_id
                    ON vendor_checklist_cross_ref(checklist_id)
                    """.trimIndent()
                )
            }
        }

        // Version 3 adds the Calendar: categories, events, and event links.
        // This SQL must match what Room generates from the entity classes.
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS categories (
                        id TEXT NOT NULL,
                        name TEXT NOT NULL,
                        color INTEGER NOT NULL,
                        emoji TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS events (
                        id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        start_time TEXT NOT NULL,
                        end_time TEXT NOT NULL,
                        category_id TEXT NOT NULL,
                        reminder_minutes_before INTEGER,
                        location TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_events_category_id ON events(category_id)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS event_vendor_cross_ref (
                        event_id TEXT NOT NULL,
                        vendor_id TEXT NOT NULL,
                        PRIMARY KEY(event_id, vendor_id),
                        FOREIGN KEY(event_id)
                            REFERENCES events(id)
                            ON DELETE CASCADE,
                        FOREIGN KEY(vendor_id)
                            REFERENCES vendors(id)
                            ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_event_vendor_cross_ref_vendor_id
                    ON event_vendor_cross_ref(vendor_id)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS event_checklist_cross_ref (
                        event_id TEXT NOT NULL,
                        checklist_id TEXT NOT NULL,
                        PRIMARY KEY(event_id, checklist_id),
                        FOREIGN KEY(event_id)
                            REFERENCES events(id)
                            ON DELETE CASCADE,
                        FOREIGN KEY(checklist_id)
                            REFERENCES checklists(id)
                            ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_event_checklist_cross_ref_checklist_id
                    ON event_checklist_cross_ref(checklist_id)
                    """.trimIndent()
                )

                insertOtherCategory(db)
            }
        }

        // Version 4 updated Checklists to match the SRS of the time: items get
        // an order (SRS R7.4e) and checklists could have several dates (the
        // SRS now allows at most one, R7.2c: the app keeps only one).
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Item order. "DEFAULT 0" must match ChecklistItem.position's
                // defaultValue, or Room will reject the migrated database.
                db.execSQL(
                    "ALTER TABLE checklist_items ADD COLUMN position INTEGER NOT NULL DEFAULT 0"
                )

                // Number existing items 0, 1, 2... within each checklist,
                // in the order they were added (SQLite's rowid).
                db.execSQL(
                    """
                    UPDATE checklist_items SET position = (
                        SELECT COUNT(*) FROM checklist_items AS earlier
                        WHERE earlier.parent_id = checklist_items.parent_id
                        AND earlier.rowid < checklist_items.rowid
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS checklist_dates (
                        checklist_id TEXT NOT NULL,
                        date TEXT NOT NULL,
                        PRIMARY KEY(checklist_id, date),
                        FOREIGN KEY(checklist_id)
                            REFERENCES checklists(id)
                            ON DELETE CASCADE
                    )
                    """.trimIndent()
                )

                // Move each checklist's old single date into the new table,
                // then clear the old column (see Checklist.legacyDate).
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO checklist_dates (checklist_id, date)
                    SELECT id, date FROM checklists WHERE date IS NOT NULL
                    """.trimIndent()
                )
                db.execSQL("UPDATE checklists SET date = NULL")
            }
        }

        // Version 5 gives each checklist date an optional time and a reminder
        // switch. Existing dates get no time and no reminder.
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE checklist_dates ADD COLUMN time TEXT")
                // "DEFAULT 0" must match ChecklistDate.remind's defaultValue.
                db.execSQL(
                    "ALTER TABLE checklist_dates ADD COLUMN remind INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        // Version 6 lets an event's reminder be a custom date and time.
        // Existing events keep their reminders as they were.
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE events ADD COLUMN custom_reminder_at TEXT")
            }
        }

        // Version 7: a checklist has at most one date. Keep each checklist's
        // earliest date (with its time and reminder) and remove the rest.
        // Dates are ISO text, so comparing them as text compares the days.
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    DELETE FROM checklist_dates WHERE EXISTS (
                        SELECT 1 FROM checklist_dates AS earlier
                        WHERE earlier.checklist_id = checklist_dates.checklist_id
                        AND earlier.date < checklist_dates.date
                    )
                    """.trimIndent()
                )
            }
        }

        // Version 8 gives existing users the starter categories.
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                insertStarterCategories(db)
            }
        }

        // Version 9 adds partner sync: when each row last changed, and this
        // phone's sync ID. Must match the SyncMeta and SyncState classes.
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sync_meta (
                        table_name TEXT NOT NULL,
                        row_key TEXT NOT NULL,
                        updated_at INTEGER NOT NULL,
                        device_id TEXT NOT NULL,
                        deleted INTEGER NOT NULL,
                        seq INTEGER NOT NULL,
                        PRIMARY KEY(table_name, row_key)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sync_meta_seq ON sync_meta(seq)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sync_state (
                        id INTEGER NOT NULL,
                        device_id TEXT NOT NULL,
                        applying INTEGER NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """.trimIndent()
                )
                SyncTriggers.install(db)
                SyncTriggers.recordExistingRows(db)
            }
        }

        // Version 10 replaces sync's triggers, which made restores and
        // checklist item edits fail. No table changes.
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                SyncTriggers.install(db)
            }
        }

        // Version 11: the wedding colours (SRS S6.1), with sync's triggers
        // for the new table.
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `wedding_colours` (
                        `id` TEXT NOT NULL,
                        `color` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                SyncTriggers.install(db)
            }
        }
    }
}
