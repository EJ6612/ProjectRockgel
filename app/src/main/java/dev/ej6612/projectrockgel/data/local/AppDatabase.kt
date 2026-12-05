package dev.ej6612.projectrockgel.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.ej6612.projectrockgel.model.Vendor
import dev.ej6612.projectrockgel.model.VendorConverters
import dev.ej6612.projectrockgel.data.local.dao.*
import dev.ej6612.projectrockgel.model.checklists.Checklist
import dev.ej6612.projectrockgel.model.checklists.ChecklistItem
import dev.ej6612.projectrockgel.data.local.entity.VendorChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventChecklistCrossRef
import dev.ej6612.projectrockgel.data.local.entity.EventVendorCrossRef
import dev.ej6612.projectrockgel.model.Category
import dev.ej6612.projectrockgel.model.Event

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
        EventChecklistCrossRef::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(DateConverters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun checklistDao(): ChecklistDao
    abstract fun vendorDao(): VendorDao
    abstract fun eventDao(): EventDao
    abstract fun categoryDao(): CategoryDao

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
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    // Fresh installs skip the migrations, so the built-in
                    // "Other" category is also added when the database is
                    // first created.
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            insertOtherCategory(db)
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
    }
}
