package org.evsyukov.perigee.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

class LibraryBackup internal constructor(
    private val context: Context,
    private val database: ReadingDatabase,
    private val preferences: ReaderPreferences,
    private val covers: Covers,
) {
    class UnsupportedVersion : IOException("This library backup needs a newer version of Perigee")
    class PendingRestore(cause: Throwable) : IOException("The library was restored and still needs its settings or covers", cause)

    private val operations = Mutex()
    private val restores = File(context.filesDir, "library-restores")

    suspend fun export(uri: Uri, appVersion: String) = export(appVersion) {
        context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the chosen document")
    }

    internal suspend fun export(appVersion: String, destination: () -> java.io.OutputStream) = runBackup {
        finishPending()
        val directory = scratch(context.cacheDir)
        try {
            val snapshot = directory.resolve(BackupArchive.DATABASE)
            withDatabase(snapshot) { copy ->
                val target = copy.openHelper.writableDatabase
                database.withTransaction {
                    target.beginTransaction()
                    try {
                        copyLibrary(database.openHelper.readableDatabase, target)
                        target.setTransactionSuccessful()
                    } finally {
                        target.endTransaction()
                    }
                }
                val pictures = directory.resolve("covers").also { it.mkdir() }
                target.query("SELECT id FROM books WHERE hasCover = 1").use { rows ->
                    while (rows.moveToNext()) {
                        val file = covers.file(rows.getString(0))
                        if (file.isFile) file.copyTo(pictures.resolve(file.name))
                    }
                }
                directory.resolve(BackupArchive.MANIFEST).writeText(
                    JSONObject()
                        .put("format", FORMAT)
                        .put("version", FORMAT_VERSION)
                        .put("appVersion", appVersion)
                        .put("schemaVersion", target.version)
                        .put("exportedAt", System.currentTimeMillis())
                        .put("counts", counts(target))
                        .toString(),
                )
            }
            preferences.writeBackup(directory.resolve(BackupArchive.PREFERENCES))
            destination().use { BackupArchive.write(directory, it) }
        } finally {
            directory.deleteRecursively()
        }
    }

    suspend fun restore(uri: Uri) = restore {
        context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the chosen document")
    }

    internal suspend fun restore(source: () -> java.io.InputStream) = runBackup {
        finishPending()
        val pending = scratch(restores)
        try {
            val compressed = pending.resolve("import.zip")
            source().use { input -> compressed.outputStream().use { input.copyTo(it) } }
            BackupArchive.extract(compressed, pending)
            compressed.delete()
            val manifestFile = pending.resolve(BackupArchive.MANIFEST)
            if (manifestFile.length() > 64 * 1024) throw IOException("The backup manifest is too large")
            val manifest = JSONObject(manifestFile.readText())
            if (manifest.getString("format") != FORMAT) throw IOException("This is not a Perigee library backup")
            val schema = manifest.getInt("schemaVersion")
            if (schema > READING_SCHEMA_VERSION || manifest.getInt("version") > FORMAT_VERSION) throw UnsupportedVersion()
            if (schema < 15 || manifest.getInt("version") != FORMAT_VERSION) throw IOException("Unknown backup format")
            val file = pending.resolve(BackupArchive.DATABASE)
            validateDatabase(file, schema)
            preferences.readBackup(pending.resolve(BackupArchive.PREFERENCES))

            withDatabase(file) { incoming ->
                val sourceDb = incoming.openHelper.writableDatabase
                val expectedCounts = manifest.getJSONObject("counts")
                val actualCounts = counts(sourceDb)
                for (table in TABLES) {
                    if (actualCounts.getLong(table) != expectedCounts.getLong(table)) throw IOException("Wrong backup row count")
                }
                sourceDb.query("SELECT id, status FROM books").use { rows ->
                    while (rows.moveToNext()) {
                        if (!fingerprint.matches(rows.getString(0)) || ReadingStatus.entries.none { it.name == rows.getString(1) }) {
                            throw IOException("Invalid book record")
                        }
                    }
                }
                validateCovers(sourceDb, pending)

                withContext(NonCancellable) {
                    database.withTransaction {
                        val target = database.openHelper.writableDatabase
                        val oldCopies = bookCopies(target)
                        target.execSQL("DELETE FROM books")
                        target.execSQL("DELETE FROM folders")
                        target.execSQL("DELETE FROM collections")
                        target.execSQL("DELETE FROM catalogs")
                        // An older complete set of marks must not be sent as deletions by the current sync device.
                        target.execSQL("DELETE FROM accounts")
                        copyLibrary(sourceDb, target)
                        for ((id, copy) in oldCopies) {
                            target.execSQL("UPDATE books SET path = ? WHERE id = ?", arrayOf(copy, id))
                        }
                        target.execSQL("INSERT INTO backup_restore(directory) VALUES (?)", arrayOf(pending.name))
                    }
                }
            }
            withContext(NonCancellable) { finishPending() }
        } finally {
            withContext(NonCancellable) {
                if (pendingName() != pending.name) pending.deleteRecursively()
            }
        }
    }

    /** Continues a restore that committed the Room transaction before the app stopped. */
    suspend fun recover() = runBackup {
        finishPending()
        restores.listFiles().orEmpty().filter { it.name.startsWith("library-") }.forEach { it.deleteRecursively() }
    }

    private suspend fun finishPending() {
        val name = pendingName() ?: return
        val directory = restores.resolve(name)
        try {
            installFiles(directory)
            database.withTransaction { database.openHelper.writableDatabase.execSQL("DELETE FROM backup_restore") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PendingRestore(e)
        }
        directory.deleteRecursively()
    }

    private suspend fun installFiles(directory: File) {
        val restored = preferences.readBackup(directory.resolve(BackupArchive.PREFERENCES))
        for (picture in directory.resolve("covers").listFiles().orEmpty()) {
            val target = covers.file(picture.nameWithoutExtension)
            target.parentFile?.mkdirs()
            val staged = File.createTempFile("cover-", ".jpg", target.parentFile)
            try {
                picture.copyTo(staged, overwrite = true)
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                staged.delete()
            }
        }
        preferences.restoreBackup(restored)
    }

    private fun pendingName(): String? = database.openHelper.readableDatabase
        .query("SELECT directory FROM backup_restore LIMIT 1").use { if (it.moveToFirst()) it.getString(0) else null }

    private inline fun withDatabase(file: File, use: (ReadingDatabase) -> Unit) {
        val copy = Room.databaseBuilder(context, ReadingDatabase::class.java, file.absolutePath)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            use(copy)
        } finally {
            copy.close()
        }
    }

    private fun scratch(parent: File): File {
        parent.mkdirs()
        return Files.createTempDirectory(parent.toPath(), "library-").toFile()
    }

    private suspend fun runBackup(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        operations.withLock {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLiteException) {
                throw IOException("Could not read the backup database", e)
            } catch (e: JSONException) {
                throw IOException("Could not read the backup metadata", e)
            } catch (e: IllegalStateException) {
                throw IOException("Could not read this library schema", e)
            } catch (e: ClassCastException) {
                throw IOException("The backup contains invalid settings", e)
            } catch (e: SecurityException) {
                throw IOException("The chosen document is unavailable", e)
            }
        }
    }

    private fun bookCopies(db: SupportSQLiteDatabase): Map<String, String> {
        val books = File(context.filesDir, "books").canonicalFile
        return buildMap {
            db.query("SELECT id, path FROM books WHERE path != ''").use { cursor ->
                while (cursor.moveToNext()) {
                    val file = File(cursor.getString(1)).canonicalFile
                    if (file.isFile && file.parentFile == books) put(cursor.getString(0), file.path)
                }
            }
        }
    }

    private fun validateDatabase(file: File, schema: Int) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            if (db.version != schema || !db.isDatabaseIntegrityOk) throw IOException("Damaged backup database")
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type IN ('view', 'trigger') OR (type = 'table' AND upper(sql) LIKE 'CREATE VIRTUAL TABLE%')",
                null,
            ).use { if (it.moveToFirst()) throw IOException("Unexpected backup database objects") }
        }
    }

    private fun validateCovers(db: SupportSQLiteDatabase, directory: File) {
        for (picture in directory.resolve("covers").listFiles().orEmpty()) {
            val bookId = picture.nameWithoutExtension
            db.query("SELECT 1 FROM books WHERE id = ?", arrayOf(bookId)).use {
                if (!it.moveToFirst()) throw IOException("Cover has no book")
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(picture.path, bounds)
            if (bounds.outHeight !in 1..Covers.HEIGHT || bounds.outWidth <= 0 || bounds.outMimeType != "image/jpeg") {
                throw IOException("Damaged cover")
            }
        }
    }

    private fun counts(db: SupportSQLiteDatabase): JSONObject = JSONObject().apply {
        for (table in TABLES) {
            db.query("SELECT COUNT(*) FROM ${identifier(table)}").use { rows ->
                check(rows.moveToFirst())
                put(table, rows.getLong(0))
            }
        }
    }

    /** Both databases use the current Room schema. Pull one row at a time through the cursor window. */
    private fun copyLibrary(from: SupportSQLiteDatabase, to: SupportSQLiteDatabase) {
        for (table in TABLES) {
            val name = identifier(table)
            val columns = to.query("SELECT * FROM $name LIMIT 0").use { it.columnNames }
            val list = columns.joinToString { identifier(it) }
            val values = columns.joinToString { "?" }
            val overrides = PORTABLE_COLUMNS[table].orEmpty()
            val projection = columns.joinToString { overrides[it] ?: identifier(it) }
            val insertSql = if (table == "catalogs") "INSERT OR REPLACE" else "INSERT"
            to.compileStatement("$insertSql INTO $name ($list) VALUES ($values)").use { insert ->
                from.query("SELECT $projection FROM $name").use { rows ->
                    while (rows.moveToNext()) {
                        for (column in columns.indices) {
                            val slot = column + 1
                            when (rows.getType(column)) {
                                Cursor.FIELD_TYPE_NULL -> insert.bindNull(slot)
                                Cursor.FIELD_TYPE_INTEGER -> insert.bindLong(slot, rows.getLong(column))
                                Cursor.FIELD_TYPE_FLOAT -> insert.bindDouble(slot, rows.getDouble(column))
                                Cursor.FIELD_TYPE_STRING -> {
                                    val value = rows.getString(column)
                                    insert.bindString(slot, if (table == "catalogs" && columns[column] == "url") publicAddress(value) else value)
                                }
                                Cursor.FIELD_TYPE_BLOB -> insert.bindBlob(slot, rows.getBlob(column))
                            }
                        }
                        insert.executeInsert()
                    }
                }
            }
        }
    }

    private fun identifier(name: String): String = "\"${name.replace("\"", "\"\"")}\""

    private fun publicAddress(value: String): String {
        val uri = Uri.parse(value)
        val authority = uri.encodedAuthority ?: return value
        if ('@' !in authority) return value
        return uri.buildUpon().encodedAuthority(authority.substringAfterLast('@')).build().toString()
    }

    companion object {
        private const val FORMAT = "perigee-library"
        private const val FORMAT_VERSION = 1
        private val fingerprint = Regex("[a-f0-9]{32}")
        private val TABLES = listOf("books", "collections", "collection_books", "bookmarks", "quotes", "page_reads", "catalogs")
        private val PORTABLE_COLUMNS = mapOf(
            "books" to mapOf(
                "path" to "''", "uri" to "NULL", "folderId" to "NULL", "fileSize" to "0", "fileModified" to "0",
                "serverBookId" to "NULL", "serverFileId" to "NULL", "serverCheckedAt" to "0", "serverLikeId" to "NULL",
                "serverLikeName" to "''", "uploadSession" to "NULL", "pushedAt" to "0", "statePushedAt" to "0",
                "reviewPushedAt" to "0", "remoteSeenAt" to "0", "marksSyncedAt" to "0",
            ),
            "bookmarks" to mapOf("sent" to "0", "serverId" to "NULL"),
            "quotes" to mapOf("sentAt" to "0", "serverId" to "NULL", "starUnsent" to "starred"),
            "catalogs" to mapOf("user" to "''", "secret" to "''"),
        )

        @Volatile
        private var instance: LibraryBackup? = null

        fun get(context: Context): LibraryBackup = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: LibraryBackup(app, ReadingDatabase.get(app), ReaderPreferences.get(app), Covers.get(app))
                .also { instance = it }
        }
    }
}
