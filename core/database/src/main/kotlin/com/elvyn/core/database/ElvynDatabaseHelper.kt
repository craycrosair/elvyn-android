package com.elvyn.core.database

import android.content.Context
import com.elvyn.core.security.KeystoreKeyManager
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * SQLCipher-encrypted local database helper with foreign keys, WAL mode, and best-effort secure_delete.
 */
class ElvynDatabaseHelper(
    context: Context,
    passphrase: ByteArray,
    dbName: String = ElvynSchema.DATABASE_NAME,
) : SQLiteOpenHelper(
    context,
    dbName,
    passphrase,
    null,
    ElvynSchema.SCHEMA_VERSION,
    0,
    null,
    null,
    false,
) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        // PRAGMA secure_delete = ON returns a result row (SQLITE_ROW) in SQLite;
        // SQLCipher's execSQL() calls nativeExecuteForChangedRowCount() and crashes with
        // "Queries can be performed using SQLiteDatabase query or rawQuery methods only."
        db.rawQuery("PRAGMA secure_delete = ON;", emptyArray()).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.beginTransaction()
        try {
            for (stmt in ElvynSchema.V1_STATEMENTS + ElvynSchema.AFTER_V2) {
                db.execSQL(stmt)
            }
            // Persist Strict Offline Mode = true on fresh install.
            db.execSQL(
                "INSERT OR IGNORE INTO app_settings(key, value, updated_at_ms) VALUES (?, ?, ?)",
                arrayOf<Any>("strict_offline_mode", "true", System.currentTimeMillis()),
            )
            db.execSQL(
                "INSERT OR IGNORE INTO app_settings(key, value, updated_at_ms) VALUES (?, ?, ?)",
                arrayOf<Any>("auto_memory_capture", "true", System.currentTimeMillis()),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.beginTransaction()
        try {
            var version = oldVersion
            if (version == 1 && newVersion >= 2) {
                for (stmt in ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION) db.execSQL(stmt)
                version = 2
            }
            if (version == 2 && newVersion >= 3) {
                for (stmt in ElvynSchema.V2_TO_V3_MIGRATION) db.execSQL(stmt)
                version = 3
            }
            if (version == 3 && newVersion >= 4) {
                for (stmt in ElvynSchema.V3_TO_V4_MIGRATION) db.execSQL(stmt)
                version = 4
            }
            if (version == 4 && newVersion >= 5) {
                for (stmt in ElvynSchema.V4_TO_V5_MIGRATION) db.execSQL(stmt)
                version = 5
            }
            if (version == 5 && newVersion >= 6) {
                for (stmt in ElvynSchema.V5_TO_V6_MIGRATION) db.execSQL(stmt)
                version = 6
            }
            if (version == 6 && newVersion >= 7) {
                for (stmt in ElvynSchema.V6_TO_V7_MIGRATION) db.execSQL(stmt)
                version = 7
            }
            if (version != newVersion) {
                throw IllegalStateException("Unsupported schema upgrade from $oldVersion to $newVersion")
            }
            // Verify referential integrity before committing schema migration.
            db.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { c ->
                if (c.moveToFirst()) {
                    throw IllegalStateException("Foreign key integrity check failed during migration $oldVersion->$newVersion")
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private val passphraseRef: ByteArray = passphrase
    private var closedForGood = false

    /**
     * Never opens the file again after [close]. The key is wiped by then, so a late read during a factory reset would
     * create a new database with an all-zero key, and the next start could not open it (AUD-015).
     */
    override val writableDatabase: SQLiteDatabase
        get() = synchronized(this) {
            check(!closedForGood) { "The database is closed." }
            super.writableDatabase
        }

    override val readableDatabase: SQLiteDatabase get() = writableDatabase

    override fun close() = synchronized(this) {
        closedForGood = true
        super.close()
        passphraseRef.fill(0)
    }

    companion object {
        @Volatile
        private var sqlcipherLoaded = false

        fun ensureLoaded() {
            if (!sqlcipherLoaded) {
                synchronized(this) {
                    if (!sqlcipherLoaded) {
                        System.loadLibrary("sqlcipher")
                        sqlcipherLoaded = true
                    }
                }
            }
        }

        fun openEncrypted(context: Context): ElvynDatabaseHelper {
            ensureLoaded()
            val keyManager = KeystoreKeyManager(context.applicationContext)
            val rawKey = keyManager.getOrCreateDatabaseKey()
            // SQLiteDatabaseConfiguration retains the passphrase ByteArray reference without copying;
            // keep dbKey alive while the helper is open (cleared in close() or on open failure).
            val dbKey = rawKey.copyOf()
            rawKey.fill(0)
            return try {
                val helper = ElvynDatabaseHelper(context.applicationContext, dbKey)
                // Force open & verify cipher immediately so key errors surface early.
                helper.writableDatabase
                helper
            } catch (t: Throwable) {
                dbKey.fill(0)
                throw t
            }
        }

        /**
         * Deletes the SQLCipher database file and its WAL/SHM/journal sidecars.
         * Caller must close any active ElvynDatabaseHelper before invoking.
         * Returns the list of files that could not be removed (empty when completely clean).
         */
        fun deleteDatabaseAndSidecars(
            context: Context,
            dbName: String = ElvynSchema.DATABASE_NAME,
        ): List<String> {
            val dbFile = context.getDatabasePath(dbName)
            val targets = listOf(
                dbFile,
                java.io.File(dbFile.path + "-wal"),
                java.io.File(dbFile.path + "-shm"),
                java.io.File(dbFile.path + "-journal"),
            )
            val remaining = mutableListOf<String>()
            for (f in targets) {
                if (f.exists() && !f.delete()) {
                    remaining += f.absolutePath
                }
            }
            return remaining
        }
    }
}
