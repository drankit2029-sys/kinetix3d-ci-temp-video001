/*
 * Kinetix3D Studio — core-platform-api
 * SQLite WAL implementation of the :core-model WalJournal contract.
 * androidx.sqlite-framework (SupportSQLiteOpenHelper) is used directly; Room is
 * deliberately not involved.
 */

package com.kinetix3d.platform.wal

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.kinetix3d.model.Mutation
import com.kinetix3d.model.MutationCodec
import com.kinetix3d.model.WalJournal
import com.kinetix3d.model.WalRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Crash-recovery journal backed by a single SQLite database under
 * `filesDir/wal/<dbName>`.
 *
 * The database is opened lazily on [Dispatchers.IO]: constructing the journal
 * (for example in `Application.onCreate`) never touches SQLite. [projectId]
 * scopes the file to `kinetix_wal_<sha256(projectId).take(16)>.db`, so switching
 * projects cannot replay another project's mutations.
 *
 * Sequence ids are cached in memory (`max(MAX(seq_id), last_applied_seq) + 1` at
 * open, incremented per insert) and never renumbered or reused, so replay
 * `seq_id > lastAppliedSeq` stays stable across checkpoints.
 *
 * Corrupt payloads fail loudly with [IllegalStateException] carrying the row's
 * seq id: silently skipping a mutation would silently fork project state.
 */
class AndroidWalJournal(
    context: Context,
    projectId: String? = null,
) : WalJournal,
    AutoCloseable {
    private val appContext = context.applicationContext
    private val databaseName = databaseNameFor(projectId)
    private val mutex = Mutex()
    private val closeState = WalCloseState<WalResources>()

    /** Open helper + database, closed together by [close] under the init lock. */
    private class WalResources(
        private val helper: SupportSQLiteOpenHelper,
        val database: SupportSQLiteDatabase,
    ) : Closeable {
        override fun close() {
            runCatching { helper.close() }
        }
    }

    /** Next sequence id, initialized from the database and advanced under [mutex]. */
    private var nextSeqIdCache: Long = 1L

    override suspend fun append(mutation: Mutation): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val db = requireDatabase()
                val payload = MutationCodec.encode(mutation)
                val timestampMs = System.currentTimeMillis()
                val seqId = nextSeqIdCache
                db.beginTransaction()
                try {
                    val values =
                        ContentValues().apply {
                            put(COLUMN_SEQ_ID, seqId)
                            put(COLUMN_TIMESTAMP_MS, timestampMs)
                            put(COLUMN_MUTATION_PROTO, payload)
                        }
                    // Sequence ids are never reused, so a conflict means corrupted state:
                    // fail loudly instead of overwriting a surviving mutation.
                    val conflictAlgorithm = SQLiteDatabase.CONFLICT_ABORT
                    val inserted = db.insert(TABLE_MUTATIONS, conflictAlgorithm, values)
                    check(inserted != -1L) { "Failed to append WAL mutation at seq_id=$seqId" }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                // Advance only after the commit succeeded: a failed commit must not
                // burn a sequence id (that would leave a permanent replay gap).
                nextSeqIdCache = seqId + 1L
                seqId
            }
        }

    override suspend fun readRecordsFrom(seqId: Long): List<WalRecord> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                requireDatabase()
                    .query(
                        "SELECT $COLUMN_SEQ_ID, $COLUMN_MUTATION_PROTO FROM $TABLE_MUTATIONS " +
                            "WHERE $COLUMN_SEQ_ID > ? ORDER BY $COLUMN_SEQ_ID ASC",
                        arrayOf<Any?>(seqId),
                    ).use { cursor ->
                        val records = ArrayList<WalRecord>(cursor.count)
                        while (cursor.moveToNext()) {
                            val rowSeqId = cursor.getLong(0)
                            val payload = cursor.getBlob(1)
                            try {
                                records.add(WalRecord(rowSeqId, MutationCodec.decode(payload)))
                            } catch (error: Exception) {
                                throw IllegalStateException(
                                    "Corrupt WAL mutation_proto at seq_id=$rowSeqId",
                                    error,
                                )
                            }
                        }
                        records
                    }
            }
        }

    /**
     * Prunes only rows that were already replayed (`seq_id <= last_applied_seq`),
     * always keeping the newest [keepLast] rows. Unapplied work is never deleted,
     * and survivors keep their original sequence ids.
     */
    override suspend fun checkpoint(keepLast: Int): Unit =
        withContext(Dispatchers.IO) {
            require(keepLast >= 0) { "keepLast must be non-negative" }
            mutex.withLock {
                val db = requireDatabase()
                db.beginTransaction()
                try {
                    db.execSQL(
                        "DELETE FROM $TABLE_MUTATIONS " +
                            "WHERE $COLUMN_SEQ_ID <= " +
                            "(SELECT $COLUMN_LAST_APPLIED FROM $TABLE_WAL_STATE WHERE $COLUMN_ID = 1) " +
                            "AND $COLUMN_SEQ_ID NOT IN (" +
                            "SELECT $COLUMN_SEQ_ID FROM $TABLE_MUTATIONS " +
                            "ORDER BY $COLUMN_SEQ_ID DESC LIMIT ?)",
                        arrayOf<Any?>(keepLast),
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

    override suspend fun lastAppliedSeq(): Long =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                requireDatabase()
                    .query(
                        "SELECT $COLUMN_LAST_APPLIED FROM $TABLE_WAL_STATE WHERE $COLUMN_ID = 1",
                    ).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                    }
            }
        }

    override suspend fun markApplied(seqId: Long): Unit =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                requireDatabase().execSQL(
                    "UPDATE $TABLE_WAL_STATE SET $COLUMN_LAST_APPLIED = MAX($COLUMN_LAST_APPLIED, ?) " +
                        "WHERE $COLUMN_ID = 1",
                    arrayOf<Any?>(seqId),
                )
            }
        }

    override fun close() {
        closeState.close()
    }

    /**
     * Double-checked lazy open. Every caller already runs on [Dispatchers.IO], but
     * the explicit `withContext` keeps the guarantee when a method is invoked from
     * a test or a future non-IO caller.
     */
    private suspend fun requireDatabase(): SupportSQLiteDatabase {
        closeState.current()?.let { return it.database }
        return withContext(Dispatchers.IO) {
            closeState.acquire { openDatabase() }.database
        }
    }

    private fun openDatabase(): WalResources {
        check(!closeState.isClosed) { "AndroidWalJournal is closed" }
        val directory = File(appContext.filesDir, WAL_DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create WAL directory ${directory.absolutePath}")
        }
        val dbFile = File(directory, databaseName)
        val configuration =
            SupportSQLiteOpenHelper.Configuration
                .builder(appContext)
                .name(dbFile.absolutePath)
                .callback(JournalOpenCallback())
                .build()
        val createdHelper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        try {
            createdHelper.setWriteAheadLoggingEnabled(true)
            val db = createdHelper.writableDatabase
            if (closeState.isClosed) {
                throw IllegalStateException("AndroidWalJournal is closed")
            }
            if (!db.enableWriteAheadLogging()) {
                Log.d(TAG, "SQLite WAL mode was not accepted for ${dbFile.absolutePath}")
            }
            // FULL (not NORMAL) so a committed WAL transaction survives abrupt power loss.
            db.execSQL("PRAGMA synchronous = FULL")
            // user_version is owned by SupportSQLiteOpenHelper's callback: never clobber it.
            db.execSQL(CREATE_MUTATIONS_TABLE)
            db.execSQL(CREATE_STATE_TABLE)
            db.execSQL(SEED_STATE_ROW)
            nextSeqIdCache = queryNextSeqId(db)
            return WalResources(createdHelper, db)
        } catch (throwable: Throwable) {
            runCatching { createdHelper.close() }
            throw throwable
        }
    }

    /**
     * [checkpoint] may prune every applied row, so `MAX(seq_id) + 1` alone would
     * restart ids at 1 after a process death while `last_applied_seq` remains high.
     * Those mutations would then land at or below the replay watermark and never
     * be replayed. Tracking the watermark keeps ids strictly increasing forever.
     */
    private fun queryNextSeqId(db: SupportSQLiteDatabase): Long {
        val highestStored =
            db.query("SELECT MAX($COLUMN_SEQ_ID) FROM $TABLE_MUTATIONS").use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
            }
        val lastApplied =
            db
                .query(
                    "SELECT $COLUMN_LAST_APPLIED FROM $TABLE_WAL_STATE WHERE $COLUMN_ID = 1",
                ).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
                }
        return maxOf(highestStored, lastApplied) + 1L
    }

    private class JournalOpenCallback : SupportSQLiteOpenHelper.Callback(SCHEMA_VERSION) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL(CREATE_MUTATIONS_TABLE)
            db.execSQL(CREATE_STATE_TABLE)
            db.execSQL(SEED_STATE_ROW)
        }

        override fun onUpgrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) = Unit

        override fun onDowngrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) {
            requireSupportedWalSchema(oldVersion, newVersion)
        }
    }

    internal companion object {
        const val TAG = "KinetixWalJournal"
        const val WAL_DIRECTORY = "wal"
        const val SCHEMA_VERSION = 1
        const val DEFAULT_DB_NAME = "kinetix_wal.db"
        const val PROJECT_DB_PREFIX = "kinetix_wal_"
        const val PROJECT_HASH_CHARS = 16
        const val TABLE_MUTATIONS = "wal_mutations"
        const val TABLE_WAL_STATE = "wal_state"
        const val COLUMN_SEQ_ID = "seq_id"
        const val COLUMN_TIMESTAMP_MS = "timestamp_ms"
        const val COLUMN_MUTATION_PROTO = "mutation_proto"
        const val COLUMN_ID = "id"
        const val COLUMN_LAST_APPLIED = "last_applied_seq"

        const val CREATE_MUTATIONS_TABLE =
            "CREATE TABLE IF NOT EXISTS $TABLE_MUTATIONS (" +
                "$COLUMN_SEQ_ID INTEGER PRIMARY KEY, " +
                "$COLUMN_TIMESTAMP_MS INTEGER NOT NULL, " +
                "$COLUMN_MUTATION_PROTO BLOB NOT NULL)"
        const val CREATE_STATE_TABLE =
            "CREATE TABLE IF NOT EXISTS $TABLE_WAL_STATE (" +
                "$COLUMN_ID INTEGER PRIMARY KEY CHECK($COLUMN_ID = 1), " +
                "$COLUMN_LAST_APPLIED INTEGER NOT NULL)"
        const val SEED_STATE_ROW =
            "INSERT OR IGNORE INTO $TABLE_WAL_STATE " +
                "($COLUMN_ID, $COLUMN_LAST_APPLIED) VALUES (1, 0)"

        val HEX_DIGITS = "0123456789abcdef".toCharArray()

        fun databaseNameFor(projectId: String?): String {
            if (projectId.isNullOrBlank()) return DEFAULT_DB_NAME
            val digest =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(projectId.toByteArray(Charsets.UTF_8))
            val hash =
                buildString(digest.size * 2) {
                    for (byte in digest) {
                        val value = byte.toInt() and 0xFF
                        append(HEX_DIGITS[value ushr 4])
                        append(HEX_DIGITS[value and 0x0F])
                    }
                }
            return "$PROJECT_DB_PREFIX${hash.take(PROJECT_HASH_CHARS)}.db"
        }
    }
}

/**
 * Pure-JVM close/open state machine used by [AndroidWalJournal].
 *
 * [acquire] runs its factory under [initLock]; [close] flips the closed flag
 * first and then waits for that lock. A resource created while a close is in
 * flight is therefore never leaked: [acquire] closes it itself and throws.
 */
internal class WalCloseState<T : Closeable> {
    private val closed = AtomicBoolean(false)
    private val initLock = Any()

    @Volatile
    private var resource: T? = null

    val isClosed: Boolean
        get() = closed.get()

    fun current(): T? = resource

    fun acquire(create: () -> T): T =
        synchronized(initLock) {
            resource?.let { return it }
            check(!closed.get()) { "AndroidWalJournal is closed" }
            val created = create()
            if (closed.get()) {
                runCatching { created.close() }
                throw IllegalStateException("AndroidWalJournal is closed")
            }
            resource = created
            created
        }

    /** Marks closed, then closes the published resource under [initLock]. Idempotent. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(initLock) {
            resource?.let { runCatching { it.close() } }
            resource = null
        }
    }
}

/** Rejects opening an older app against a newer WAL schema (silent corruption). */
internal fun requireSupportedWalSchema(
    oldVersion: Int,
    newVersion: Int,
) {
    if (newVersion < oldVersion) {
        throw IllegalStateException("WAL schema downgrade from $oldVersion to $newVersion is not supported")
    }
}
