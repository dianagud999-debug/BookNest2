package com.booknest.app

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import java.util.UUID

object SyncStatus {
    const val SYNCED = "SYNCED"
    const val PENDING_UPLOAD = "PENDING_UPLOAD"
    const val PENDING_DELETE = "PENDING_DELETE"
    const val CONFLICT = "CONFLICT"
}

@Entity(tableName = "books")
data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val author: String,
    val status: String,
    val pages: Int,
    val current: Int,
    val isbn: String? = null,
    val description: String = "",
    val coverUrl: String? = null,
    val remoteId: String = UUID.randomUUID().toString(),
    val updatedAt: Long = System.currentTimeMillis(),
    val version: Long = 1L,
    val syncStatus: String = SyncStatus.PENDING_UPLOAD,
    val isDeleted: Boolean = false,
    val lastSyncedAt: Long = 0L,
    val conflictPayload: String? = null
)

@Entity(tableName = "diary_entries")
data class DiaryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val photoPath: String? = null
)

@Entity(tableName = "reading_sessions")
data class ReadingSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val durationSeconds: Int,
    val startedAt: Long = System.currentTimeMillis()
)

@Dao
interface ReadingSessionDao {
    @Query("SELECT * FROM reading_sessions ORDER BY startedAt DESC")
    fun observeSessions(): Flow<List<ReadingSessionEntity>>

    @Insert
    suspend fun insertSession(session: ReadingSessionEntity)
}

@Dao
interface BookDao {
    @Query("SELECT * FROM books WHERE isDeleted = 0 ORDER BY updatedAt DESC, id DESC")
    fun observeBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE syncStatus = 'CONFLICT' AND isDeleted = 0 ORDER BY updatedAt DESC")
    fun observeConflicts(): Flow<List<BookEntity>>

    @Query("SELECT COUNT(*) FROM books WHERE syncStatus IN ('PENDING_UPLOAD', 'PENDING_DELETE')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM books WHERE isDeleted = 0")
    suspend fun countBooks(): Int

    @Query("SELECT COUNT(*) FROM books")
    suspend fun countAllBooks(): Int

    @Query("SELECT * FROM books")
    suspend fun getAllBooksIncludingDeleted(): List<BookEntity>

    @Query("SELECT * FROM books WHERE syncStatus IN ('PENDING_UPLOAD', 'PENDING_DELETE')")
    suspend fun getPendingBooks(): List<BookEntity>

    @Query("SELECT * FROM books WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getByRemoteId(remoteId: String): BookEntity?

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    suspend fun getById(bookId: Int): BookEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBook(book: BookEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBooks(books: List<BookEntity>)

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query("DELETE FROM books WHERE id = :bookId")
    suspend fun deleteBook(bookId: Int)
}

@Dao
interface DiaryDao {
    @Query("SELECT * FROM diary_entries ORDER BY createdAt DESC")
    fun observeEntries(): Flow<List<DiaryEntryEntity>>

    @Insert
    suspend fun insertEntry(entry: DiaryEntryEntity)

    @Update
    suspend fun updateEntry(entry: DiaryEntryEntity)

    @Query("DELETE FROM diary_entries WHERE id = :entryId")
    suspend fun deleteEntry(entryId: Int)
}

@Database(
    entities = [BookEntity::class, DiaryEntryEntity::class, ReadingSessionEntity::class],
    version = 4,
    exportSchema = false
)
abstract class BookNestDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun diaryDao(): DiaryDao
    abstract fun readingSessionDao(): ReadingSessionDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS reading_sessions (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "durationSeconds INTEGER NOT NULL, " +
                        "startedAt INTEGER NOT NULL)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN remoteId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN version INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE books ADD COLUMN syncStatus TEXT NOT NULL DEFAULT 'PENDING_UPLOAD'")
                db.execSQL("ALTER TABLE books ADD COLUMN isDeleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN lastSyncedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN conflictPayload TEXT")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE diary_entries ADD COLUMN photoPath TEXT")
            }
        }

        @Volatile
        private var INSTANCE: BookNestDatabase? = null

        fun getInstance(context: Context): BookNestDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    BookNestDatabase::class.java,
                    "booknest.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { INSTANCE = it }
            }
    }
}
