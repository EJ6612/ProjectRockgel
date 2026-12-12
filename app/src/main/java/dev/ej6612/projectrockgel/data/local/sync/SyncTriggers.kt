// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.local.sync

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The tables partner sync copies, and how each row is named in [SyncMeta].
 *
 * The order matters: parents come before the rows that point at them, so
 * changes are saved parents first and deletions children first.
 */
enum class SyncTable(val tableName: String, private val keyColumns: List<String>) {
    Categories("categories", listOf("id")),
    Vendors("vendors", listOf("id")),
    Checklists("checklists", listOf("id")),
    ChecklistItems("checklist_items", listOf("id")),
    ChecklistDates("checklist_dates", listOf("checklist_id", "date")),
    Events("events", listOf("id")),
    EventVendorLinks("event_vendor_cross_ref", listOf("event_id", "vendor_id")),
    EventChecklistLinks("event_checklist_cross_ref", listOf("event_id", "checklist_id")),
    VendorChecklistLinks("vendor_checklist_cross_ref", listOf("vendor_id", "checklist_id")),
    // Database version 11. Points at nothing, and nothing points at it.
    WeddingColours("wedding_colours", listOf("id"));

    /** SQL for a row's key, e.g. NEW.checklist_id || '|' || NEW.date. */
    fun keySql(row: String): String = keyColumns.joinToString(" || '|' || ") { "$row.$it" }

    companion object {
        fun byTableName(name: String): SyncTable? = entries.firstOrNull { it.tableName == name }

        /** Joins the parts of a two-column key the same way the triggers do. */
        fun key(vararg parts: String): String = parts.joinToString(KEY_SEPARATOR)

        const val KEY_SEPARATOR = "|"
    }
}

/**
 * Database triggers that record every change in [SyncMeta], so partner
 * sync knows what changed without the rest of the app doing anything.
 *
 * Each insert, update or delete stamps the row's entry with the time, this
 * phone's ID and the next change number. The time is never earlier than the
 * entry's previous time plus one millisecond, so an edit made here always
 * counts as newer than the version it replaced, even if the partner's
 * clock is ahead (the core of a "hybrid logical clock").
 *
 * Each stamp is an UPDATE of the existing entry, then an INSERT only if
 * there is none, so neither statement can hit a duplicate key. It must not
 * rely on INSERT OR REPLACE: SQLite lets the statement that fires a trigger
 * override the trigger's own conflict handling, so Room's
 * "INSERT OR ABORT" and "UPDATE OR ABORT" turned it into a failure (every
 * restore, and every checklist item edit, failed), and "INSERT OR IGNORE"
 * silently skipped the stamp.
 */
object SyncTriggers {

    // Now, in milliseconds since 1970, from SQLite's own clock.
    private const val NOW_MS = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"
    private const val DEVICE = "(SELECT device_id FROM sync_state WHERE id = 1)"
    private const val NEXT_SEQ = "(SELECT COALESCE(MAX(seq), 0) + 1 FROM sync_meta)"
    private const val NOT_APPLYING = "(SELECT applying FROM sync_state WHERE id = 1) = 0"

    /** Creates sync's own state row and the triggers. Safe to run more than once. */
    fun install(db: SupportSQLiteDatabase) {
        // Older versions of the triggers are replaced (database version 10).
        SyncTable.entries.forEach { table ->
            listOf("insert", "update", "delete").forEach { action ->
                db.execSQL("DROP TRIGGER IF EXISTS sync_${table.tableName}_$action")
            }
        }

        // A random 128-bit ID for this phone.
        db.execSQL(
            "INSERT OR IGNORE INTO sync_state (id, device_id, applying) " +
                    "VALUES (1, lower(hex(randomblob(16))), 0)"
        )
        // A crash can't leave this on (it is only set inside a transaction),
        // but make sure.
        db.execSQL("UPDATE sync_state SET applying = 0 WHERE id = 1")

        existingTables(db).forEach { table ->
            val name = table.tableName
            val newKey = table.keySql("NEW")
            val oldKey = table.keySql("OLD")

            db.execSQL(
                """
                CREATE TRIGGER sync_${name}_insert AFTER INSERT ON $name
                WHEN $NOT_APPLYING
                BEGIN
                    ${stamp(name, newKey, deleted = false)}
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER sync_${name}_update AFTER UPDATE ON $name
                WHEN $NOT_APPLYING
                BEGIN
                    ${stamp(name, oldKey, deleted = true, onlyIf = "$oldKey <> $newKey")}
                    ${stamp(name, newKey, deleted = false)}
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER sync_${name}_delete AFTER DELETE ON $name
                WHEN $NOT_APPLYING
                BEGIN
                    ${stamp(name, oldKey, deleted = true)}
                END
                """.trimIndent()
            )
        }
    }

    /**
     * Adds an entry for every row already in the database, dated 0 (older
     * than any real change), when sync is first added (database version 9).
     */
    fun recordExistingRows(db: SupportSQLiteDatabase) {
        existingTables(db).forEach { table ->
            db.execSQL(
                "INSERT OR IGNORE INTO sync_meta " +
                        "(table_name, row_key, updated_at, device_id, deleted, seq) " +
                        "SELECT '${table.tableName}', ${table.keySql(table.tableName)}, 0, $DEVICE, 0, 1 " +
                        "FROM ${table.tableName}"
            )
        }
    }

    /**
     * The synced tables [db] has. An older migration (such as 8 to 9) runs
     * before later tables, such as the wedding colours (version 11), are
     * created; their own migration installs their triggers.
     */
    private fun existingTables(db: SupportSQLiteDatabase): List<SyncTable> {
        val names = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(0)
        }
        return SyncTable.entries.filter { it.tableName in names }
    }

    /**
     * Statements recording a change to row [key] of [table]: updates its
     * entry, or adds one if it has none. See the class comment for why this
     * isn't one INSERT OR REPLACE.
     */
    private fun stamp(table: String, key: String, deleted: Boolean, onlyIf: String = "1"): String {
        val entry = "table_name = '$table' AND row_key = $key"
        val deletedValue = if (deleted) 1 else 0
        return """
            UPDATE sync_meta
            SET updated_at = MAX($NOW_MS, updated_at + 1), device_id = $DEVICE,
                deleted = $deletedValue, seq = $NEXT_SEQ
            WHERE $entry AND $onlyIf;
            INSERT INTO sync_meta (table_name, row_key, updated_at, device_id, deleted, seq)
            SELECT '$table', $key, $NOW_MS, $DEVICE, $deletedValue, $NEXT_SEQ
            WHERE $onlyIf AND NOT EXISTS (SELECT 1 FROM sync_meta WHERE $entry);
        """.trimIndent()
    }
}
