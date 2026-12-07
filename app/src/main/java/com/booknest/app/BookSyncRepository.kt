package com.booknest.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.SetOptions
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

data class RemoteBookSnapshot(
    val remoteId: String,
    val title: String,
    val author: String,
    val status: String,
    val pages: Int,
    val current: Int,
    val isbn: String? = null,
    val description: String = "",
    val coverUrl: String? = null,
    val updatedAt: Long = 0L,
    val version: Long = 1L,
    val isDeleted: Boolean = false
)

enum class ConflictResolutionStrategy {
    KEEP_LOCAL,
    USE_CLOUD,
    MERGE_PROGRESS
}

data class SyncUiState(
    val isSyncing: Boolean = false,
    val lastSyncedAt: Long = 0L,
    val lastError: String? = null
)

class BookSyncRepository(
    context: Context,
    private val bookDao: BookDao,
    private val networkMonitor: NetworkMonitor
) {
    private val appContext = context.applicationContext
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val firestore: FirebaseFirestore? = runCatching {
        if (FirebaseApp.getApps(appContext).isNotEmpty()) {
            FirebaseFirestore.getInstance().also { db ->
                runCatching {
                    val settings = FirebaseFirestoreSettings.Builder()
                        .setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
                        .build()
                    db.firestoreSettings = settings
                }
            }
        } else {
            null
        }
    }.getOrNull()

    private var activeUid: String? = null
    private var snapshotListener: ListenerRegistration? = null

    private val _syncState = MutableStateFlow(SyncUiState())
    val syncState: StateFlow<SyncUiState> = _syncState.asStateFlow()

    val booksFlow: Flow<List<BookEntity>> = bookDao.observeBooks()
    val conflictsFlow: Flow<List<BookEntity>> = bookDao.observeConflicts()
    val pendingCountFlow: Flow<Int> = bookDao.observePendingCount()

    init {
        scope.launch {
            ensureRemoteIds()
            networkMonitor.isOnline.collect { online ->
                if (online && activeUid != null) {
                    syncNow()
                }
            }
        }
    }

    fun startRealtimeSync(uid: String) {
        if (activeUid == uid && snapshotListener != null) return
        stopRealtimeSync()
        activeUid = uid
        val db = firestore ?: return

        val collectionRef = db.collection("users").document(uid).collection("books")
        snapshotListener = collectionRef.addSnapshotListener { snapshot, error ->
            if (error != null) {
                _syncState.value = _syncState.value.copy(
                    lastError = "Ошибка синхронизации: ${error.localizedMessage ?: "нет связи"}"
                )
                return@addSnapshotListener
            }
            val documents = snapshot?.documents ?: return@addSnapshotListener
            scope.launch {
                reconcileRemoteDocuments(documents)
                if (networkMonitor.isOnline.value) {
                    pushPendingChanges()
                }
            }
        }

        if (networkMonitor.isOnline.value) {
            scope.launch { syncNow() }
        }
    }

    fun stopRealtimeSync() {
        snapshotListener?.remove()
        snapshotListener = null
        activeUid = null
        _syncState.value = SyncUiState()
    }

    suspend fun seedDemoBooksIfEmpty() = withContext(Dispatchers.IO) {
        if (bookDao.countAllBooks() == 0) {
            val now = System.currentTimeMillis()
            val demos = listOf(
                BookEntity(
                    title = "Маленький принц",
                    author = "Антуан де Сент-Экзюпери",
                    status = "Читаю",
                    pages = 96,
                    current = 42,
                    remoteId = UUID.randomUUID().toString(),
                    updatedAt = now,
                    syncStatus = SyncStatus.PENDING_UPLOAD
                ),
                BookEntity(
                    title = "Гордость и предубеждение",
                    author = "Джейн Остин",
                    status = "Хочу прочитать",
                    pages = 432,
                    current = 0,
                    remoteId = UUID.randomUUID().toString(),
                    updatedAt = now - 1000L,
                    syncStatus = SyncStatus.PENDING_UPLOAD
                ),
                BookEntity(
                    title = "Норвежский лес",
                    author = "Харуки Мураками",
                    status = "Прочитано",
                    pages = 296,
                    current = 296,
                    remoteId = UUID.randomUUID().toString(),
                    updatedAt = now - 2000L,
                    syncStatus = SyncStatus.PENDING_UPLOAD
                )
            )
            bookDao.insertBooks(demos)
        }
    }

    suspend fun addBook(
        title: String,
        author: String,
        status: String = "Хочу прочитать",
        pages: Int = 0,
        current: Int = 0,
        isbn: String? = null,
        description: String = "",
        coverUrl: String? = null
    ) = withContext(Dispatchers.IO) {
        val safePages = pages.coerceAtLeast(0)
        val safeCurrent = if (safePages > 0) current.coerceIn(0, safePages) else current.coerceAtLeast(0)
        val entity = BookEntity(
            title = title.trim(),
            author = author.trim().ifBlank { "Автор не указан" },
            status = status,
            pages = safePages,
            current = safeCurrent,
            isbn = isbn,
            description = description,
            coverUrl = coverUrl,
            remoteId = UUID.randomUUID().toString(),
            updatedAt = System.currentTimeMillis(),
            version = 1L,
            syncStatus = SyncStatus.PENDING_UPLOAD,
            isDeleted = false
        )
        bookDao.insertBook(entity)
        triggerSyncIfOnline()
    }

    suspend fun updateBook(
        bookId: Int,
        title: String,
        author: String,
        status: String,
        pages: Int,
        current: Int,
        coverUrl: String? = null
    ) = withContext(Dispatchers.IO) {
        val existing = bookDao.getById(bookId) ?: return@withContext
        val safePages = pages.coerceAtLeast(0)
        val normalizedCurrent = when {
            status == "Прочитано" && safePages > 0 -> safePages
            safePages > 0 -> current.coerceIn(0, safePages)
            else -> current.coerceAtLeast(0)
        }
        val normalizedStatus = when {
            safePages > 0 && normalizedCurrent >= safePages -> "Прочитано"
            else -> status
        }
        val updated = existing.copy(
            title = title.trim().ifBlank { existing.title },
            author = author.trim().ifBlank { "Автор не указан" },
            status = normalizedStatus,
            pages = safePages,
            current = normalizedCurrent,
            coverUrl = coverUrl,
            remoteId = existing.remoteId.ifBlank { UUID.randomUUID().toString() },
            updatedAt = System.currentTimeMillis(),
            version = existing.version + 1L,
            syncStatus = SyncStatus.PENDING_UPLOAD,
            conflictPayload = null
        )
        bookDao.updateBook(updated)
        triggerSyncIfOnline()
    }

    suspend fun deleteBook(bookId: Int) = withContext(Dispatchers.IO) {
        val existing = bookDao.getById(bookId) ?: return@withContext
        if (existing.lastSyncedAt == 0L && activeUid == null) {
            bookDao.deleteBook(bookId)
        } else {
            bookDao.updateBook(
                existing.copy(
                    isDeleted = true,
                    updatedAt = System.currentTimeMillis(),
                    version = existing.version + 1L,
                    syncStatus = SyncStatus.PENDING_DELETE,
                    conflictPayload = null
                )
            )
            triggerSyncIfOnline()
        }
    }

    fun parseConflictSnapshot(book: BookEntity): RemoteBookSnapshot? {
        val payload = book.conflictPayload ?: return null
        return runCatching { gson.fromJson(payload, RemoteBookSnapshot::class.java) }.getOrNull()
    }

    suspend fun resolveConflict(bookId: Int, strategy: ConflictResolutionStrategy) = withContext(Dispatchers.IO) {
        val local = bookDao.getById(bookId) ?: return@withContext
        val remote = parseConflictSnapshot(local) ?: run {
            bookDao.updateBook(local.copy(syncStatus = SyncStatus.PENDING_UPLOAD, conflictPayload = null))
            triggerSyncIfOnline()
            return@withContext
        }
        val now = System.currentTimeMillis()
        val baseVersion = maxOf(local.version, remote.version) + 1L
        val resolved = when (strategy) {
            ConflictResolutionStrategy.KEEP_LOCAL -> local.copy(
                updatedAt = now,
                version = baseVersion,
                lastSyncedAt = maxOf(local.updatedAt, remote.updatedAt),
                syncStatus = SyncStatus.PENDING_UPLOAD,
                conflictPayload = null
            )

            ConflictResolutionStrategy.USE_CLOUD -> local.copy(
                title = remote.title,
                author = remote.author,
                status = remote.status,
                pages = remote.pages,
                current = remote.current,
                isbn = remote.isbn,
                description = remote.description,
                coverUrl = remote.coverUrl,
                updatedAt = remote.updatedAt,
                version = remote.version,
                isDeleted = remote.isDeleted,
                lastSyncedAt = remote.updatedAt,
                syncStatus = SyncStatus.SYNCED,
                conflictPayload = null
            )

            ConflictResolutionStrategy.MERGE_PROGRESS -> {
                val useRemoteMeta = remote.updatedAt > local.updatedAt
                val mergedPages = maxOf(local.pages, remote.pages)
                val rawCurrent = maxOf(local.current, remote.current)
                val mergedCurrent = if (mergedPages > 0) rawCurrent.coerceAtMost(mergedPages) else rawCurrent
                val mergedStatus = when {
                    local.status == "Прочитано" || remote.status == "Прочитано" -> "Прочитано"
                    mergedPages > 0 && mergedCurrent >= mergedPages -> "Прочитано"
                    local.status == "Читаю" || remote.status == "Читаю" || mergedCurrent > 0 -> "Читаю"
                    else -> "Хочу прочитать"
                }
                local.copy(
                    title = if (useRemoteMeta) remote.title else local.title,
                    author = if (useRemoteMeta) remote.author else local.author,
                    description = if (useRemoteMeta) remote.description else local.description,
                    coverUrl = if (useRemoteMeta) remote.coverUrl ?: local.coverUrl else local.coverUrl ?: remote.coverUrl,
                    pages = mergedPages,
                    current = if (mergedStatus == "Прочитано" && mergedPages > 0) mergedPages else mergedCurrent,
                    status = mergedStatus,
                    updatedAt = now,
                    version = baseVersion,
                    lastSyncedAt = maxOf(local.updatedAt, remote.updatedAt),
                    syncStatus = SyncStatus.PENDING_UPLOAD,
                    conflictPayload = null
                )
            }
        }
        bookDao.updateBook(resolved)
        if (resolved.syncStatus != SyncStatus.SYNCED) {
            triggerSyncIfOnline()
        }
    }

    suspend fun syncNow() = withContext(Dispatchers.IO) {
        val uid = activeUid ?: return@withContext
        val db = firestore ?: return@withContext
        if (!networkMonitor.isOnline.value) {
            _syncState.value = _syncState.value.copy(
                isSyncing = false,
                lastError = "Нет интернета. Изменения сохранены локально и отправятся позже."
            )
            return@withContext
        }

        syncMutex.withLock {
            _syncState.value = _syncState.value.copy(isSyncing = true, lastError = null)
            runCatching {
                ensureRemoteIds()
                val collectionRef = db.collection("users").document(uid).collection("books")
                val remoteSnap = collectionRef.get().await()
                reconcileRemoteDocuments(remoteSnap.documents)
                pushPendingChangesInternal(uid, db)
                _syncState.value = SyncUiState(
                    isSyncing = false,
                    lastSyncedAt = System.currentTimeMillis(),
                    lastError = null
                )
            }.onFailure { error ->
                _syncState.value = _syncState.value.copy(
                    isSyncing = false,
                    lastError = error.localizedMessage ?: "Не удалось завершить синхронизацию"
                )
            }
        }
    }

    private fun triggerSyncIfOnline() {
        if (activeUid != null && networkMonitor.isOnline.value) {
            scope.launch { pushPendingChanges() }
        }
    }

    private suspend fun ensureRemoteIds() {
        val all = bookDao.getAllBooksIncludingDeleted()
        val now = System.currentTimeMillis()
        all.forEach { book ->
            if (book.remoteId.isBlank() || book.updatedAt == 0L) {
                bookDao.updateBook(
                    book.copy(
                        remoteId = book.remoteId.ifBlank { UUID.randomUUID().toString() },
                        updatedAt = if (book.updatedAt == 0L) now else book.updatedAt
                    )
                )
            }
        }
    }

    private suspend fun pushPendingChanges() {
        val uid = activeUid ?: return
        val db = firestore ?: return
        if (!networkMonitor.isOnline.value) return
        syncMutex.withLock {
            _syncState.value = _syncState.value.copy(isSyncing = true, lastError = null)
            runCatching {
                pushPendingChangesInternal(uid, db)
                _syncState.value = SyncUiState(
                    isSyncing = false,
                    lastSyncedAt = System.currentTimeMillis(),
                    lastError = null
                )
            }.onFailure { error ->
                _syncState.value = _syncState.value.copy(
                    isSyncing = false,
                    lastError = error.localizedMessage ?: "Ошибка отправки изменений"
                )
            }
        }
    }

    private suspend fun pushPendingChangesInternal(uid: String, db: FirebaseFirestore) {
        val collectionRef = db.collection("users").document(uid).collection("books")
        val pending = bookDao.getPendingBooks()
        for (local in pending) {
            val remoteId = local.remoteId.ifBlank { UUID.randomUUID().toString() }
            val docRef = collectionRef.document(remoteId)

            val existingRemoteDoc = runCatching { docRef.get().await() }.getOrNull()
            val remote = existingRemoteDoc?.takeIf { it.exists() }?.toRemoteBookSnapshot()
            if (remote != null &&
                local.lastSyncedAt > 0L &&
                remote.updatedAt > local.lastSyncedAt &&
                !local.hasSameContentAs(remote) &&
                !local.isDeleted
            ) {
                bookDao.updateBook(
                    local.copy(
                        remoteId = remoteId,
                        syncStatus = SyncStatus.CONFLICT,
                        conflictPayload = gson.toJson(remote)
                    )
                )
                continue
            }

            // Локальный путь к файлу обложки не отправляем на другие устройства, сохраняем только URL
            val cloudCover = local.coverUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val payload = mapOf(
                "remoteId" to remoteId,
                "title" to local.title,
                "author" to local.author,
                "status" to local.status,
                "pages" to local.pages,
                "current" to local.current,
                "isbn" to local.isbn,
                "description" to local.description,
                "coverUrl" to cloudCover,
                "updatedAt" to local.updatedAt,
                "version" to local.version,
                "isDeleted" to local.isDeleted
            )
            docRef.set(payload, SetOptions.merge()).await()
            bookDao.updateBook(
                local.copy(
                    remoteId = remoteId,
                    syncStatus = SyncStatus.SYNCED,
                    lastSyncedAt = local.updatedAt,
                    conflictPayload = null
                )
            )
        }
    }

    private suspend fun reconcileRemoteDocuments(documents: List<DocumentSnapshot>) {
        for (doc in documents) {
            val remote = doc.toRemoteBookSnapshot() ?: continue
            val local = bookDao.getByRemoteId(remote.remoteId)
            if (local == null) {
                if (!remote.isDeleted) {
                    bookDao.insertBook(
                        BookEntity(
                            title = remote.title,
                            author = remote.author,
                            status = remote.status,
                            pages = remote.pages,
                            current = remote.current,
                            isbn = remote.isbn,
                            description = remote.description,
                            coverUrl = remote.coverUrl,
                            remoteId = remote.remoteId,
                            updatedAt = remote.updatedAt,
                            version = remote.version,
                            syncStatus = SyncStatus.SYNCED,
                            isDeleted = false,
                            lastSyncedAt = remote.updatedAt
                        )
                    )
                }
                continue
            }

            if (local.hasSameContentAs(remote)) {
                if (local.syncStatus != SyncStatus.SYNCED || local.conflictPayload != null) {
                    bookDao.updateBook(
                        local.copy(
                            syncStatus = SyncStatus.SYNCED,
                            lastSyncedAt = maxOf(local.updatedAt, remote.updatedAt),
                            version = maxOf(local.version, remote.version),
                            conflictPayload = null
                        )
                    )
                }
                continue
            }

            when (local.syncStatus) {
                SyncStatus.SYNCED -> {
                    if (remote.updatedAt >= local.updatedAt || remote.version > local.version) {
                        val preservedCover = remote.coverUrl ?: local.coverUrl
                        bookDao.updateBook(
                            local.copy(
                                title = remote.title,
                                author = remote.author,
                                status = remote.status,
                                pages = remote.pages,
                                current = remote.current,
                                isbn = remote.isbn,
                                description = remote.description,
                                coverUrl = preservedCover,
                                updatedAt = remote.updatedAt,
                                version = remote.version,
                                isDeleted = remote.isDeleted,
                                lastSyncedAt = remote.updatedAt,
                                syncStatus = SyncStatus.SYNCED,
                                conflictPayload = null
                            )
                        )
                    }
                }

                SyncStatus.PENDING_UPLOAD, SyncStatus.CONFLICT -> {
                    if (remote.updatedAt > local.lastSyncedAt) {
                        bookDao.updateBook(
                            local.copy(
                                syncStatus = SyncStatus.CONFLICT,
                                conflictPayload = gson.toJson(remote)
                            )
                        )
                    }
                }

                SyncStatus.PENDING_DELETE -> {
                    if (remote.isDeleted) {
                        bookDao.updateBook(
                            local.copy(
                                isDeleted = true,
                                syncStatus = SyncStatus.SYNCED,
                                lastSyncedAt = remote.updatedAt
                            )
                        )
                    }
                }
            }
        }
    }

    private fun DocumentSnapshot.toRemoteBookSnapshot(): RemoteBookSnapshot? {
        val title = getString("title") ?: return null
        return RemoteBookSnapshot(
            remoteId = getString("remoteId") ?: id,
            title = title,
            author = getString("author") ?: "Автор не указан",
            status = getString("status") ?: "Хочу прочитать",
            pages = (getLong("pages") ?: 0L).toInt(),
            current = (getLong("current") ?: 0L).toInt(),
            isbn = getString("isbn"),
            description = getString("description") ?: "",
            coverUrl = getString("coverUrl"),
            updatedAt = getLong("updatedAt") ?: 0L,
            version = getLong("version") ?: 1L,
            isDeleted = getBoolean("isDeleted") ?: false
        )
    }

    private fun BookEntity.hasSameContentAs(remote: RemoteBookSnapshot): Boolean =
        title == remote.title &&
            author == remote.author &&
            status == remote.status &&
            pages == remote.pages &&
            current == remote.current &&
            isDeleted == remote.isDeleted
}
