package com.booknest.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val Cream = Color(0xFFFFFAF5)
internal val Rose = Color(0xFFE8C8D2)
internal val RoseDark = Color(0xFF9B687D)
internal val Sage = Color(0xFFDCE8DA)
internal val Ink = Color(0xFF443A40)
internal val Lilac = Color(0xFFE8E3F1)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BookNestApp() }
    }
}

@Composable
fun BookNestApp() {
    val context = LocalContext.current
    val database = remember { BookNestDatabase.getInstance(context) }
    val networkMonitor = remember { NetworkMonitor(context) }
    val authManager = remember { AuthManager(context) }
    val repository = remember { BookSyncRepository(context, database.bookDao(), networkMonitor) }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            repository.stopRealtimeSync()
            authManager.close()
            networkMonitor.stop()
        }
    }

    val books by repository.booksFlow.collectAsState(initial = emptyList())
    val conflicts by repository.conflictsFlow.collectAsState(initial = emptyList())
    val pendingCount by repository.pendingCountFlow.collectAsState(initial = 0)
    val sessions by database.readingSessionDao().observeSessions().collectAsState(initial = emptyList())
    val authState by authManager.authState.collectAsState()
    val isOnline by networkMonitor.isOnline.collectAsState()
    val syncState by repository.syncState.collectAsState()

    var tab by remember { mutableStateOf("Домой") }
    var showAdd by remember { mutableStateOf(false) }
    var showAuthDialog by remember { mutableStateOf(false) }
    var editingBook by remember { mutableStateOf<BookEntity?>(null) }
    var resolvingConflictBook by remember { mutableStateOf<BookEntity?>(null) }

    var newTitle by remember { mutableStateOf("") }
    var newAuthor by remember { mutableStateOf("") }
    var newPages by remember { mutableStateOf("") }
    var newCoverPath by remember { mutableStateOf<String?>(null) }

    val newBookCoverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = copyImageToInternalStorage(context, uri, "book_covers")
                if (saved != null) newCoverPath = saved
            }
        }
    }

    LaunchedEffect(Unit) {
        repository.seedDemoBooksIfEmpty()
    }

    LaunchedEffect(authState) {
        when (val state = authState) {
            is AuthState.SignedIn -> repository.startRealtimeSync(state.uid)
            else -> repository.stopRealtimeSync()
        }
    }

    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = RoseDark,
            secondary = Color(0xFF789078),
            background = Cream,
            surface = Color.White,
            onBackground = Ink,
            onSurface = Ink
        )
    ) {
        Scaffold(
            containerColor = Cream,
            bottomBar = {
                NavigationBar(containerColor = Color.White) {
                    val navItems = listOf("Домой", "Книги", "Сканер", "Таймер", "Дневник", "Профиль")
                    val icons = listOf(
                        Icons.Rounded.Home,
                        Icons.Rounded.MenuBook,
                        Icons.Rounded.Search,
                        Icons.Rounded.Timer,
                        Icons.Rounded.EditNote,
                        Icons.Rounded.Person
                    )
                    navItems.forEachIndexed { i, name ->
                        NavigationBarItem(
                            selected = tab == name,
                            onClick = { tab = name },
                            icon = { Icon(icons[i], contentDescription = name) },
                            label = { Text(name, fontSize = 10.sp) }
                        )
                    }
                }
            },
            floatingActionButton = {
                if (tab == "Книги") FloatingActionButton(
                    onClick = { showAdd = true },
                    containerColor = Rose,
                    contentColor = Ink
                ) { Icon(Icons.Rounded.Add, contentDescription = "Добавить книгу") }
            }
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                when (tab) {
                    "Домой" -> HomeScreen(
                        books = books,
                        sessions = sessions,
                        onBookClick = { book ->
                            if (book.syncStatus == SyncStatus.CONFLICT) resolvingConflictBook = book
                            else editingBook = book
                        },
                        navigate = { tab = it }
                    )

                    "Книги" -> LibraryScreen(
                        books = books,
                        authState = authState,
                        isOnline = isOnline,
                        syncState = syncState,
                        pendingCount = pendingCount,
                        conflictCount = conflicts.size,
                        onBookClick = { book ->
                            if (book.syncStatus == SyncStatus.CONFLICT) resolvingConflictBook = book
                            else editingBook = book
                        },
                        onSyncNow = { scope.launch { repository.syncNow() } },
                        onOpenAuth = { showAuthDialog = true },
                        onOpenConflicts = { conflicts.firstOrNull()?.let { resolvingConflictBook = it } }
                    )

                    "Сканер" -> IsbnScannerScreen { scanned ->
                        scope.launch {
                            repository.addBook(
                                title = scanned.title,
                                author = scanned.author,
                                status = "Хочу прочитать",
                                pages = scanned.pages,
                                current = 0,
                                isbn = scanned.isbn,
                                description = scanned.description,
                                coverUrl = scanned.coverUrl
                            )
                            tab = "Книги"
                        }
                    }

                    "Таймер" -> TimerScreen(database.readingSessionDao())
                    "Дневник" -> DiaryScreen(database.diaryDao())
                    else -> ProfileScreen(
                        books = books,
                        sessions = sessions,
                        authState = authState,
                        isOnline = isOnline,
                        syncState = syncState,
                        pendingCount = pendingCount,
                        conflictCount = conflicts.size,
                        onOpenAuth = { showAuthDialog = true },
                        onSignOut = {
                            authManager.signOut()
                            repository.stopRealtimeSync()
                        },
                        onSyncNow = { scope.launch { repository.syncNow() } },
                        onOpenConflicts = { conflicts.firstOrNull()?.let { resolvingConflictBook = it } }
                    )
                }
            }
        }

        if (showAdd) {
            AlertDialog(
                onDismissRequest = {
                    showAdd = false
                    newCoverPath = null
                },
                title = { Text("Новая книга") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = 60.dp, height = 84.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Lilac),
                                contentAlignment = Alignment.Center
                            ) {
                                val model = resolveImageModel(newCoverPath)
                                if (model != null) {
                                    AsyncImage(
                                        model = model,
                                        contentDescription = "Обложка",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Rounded.MenuBook, contentDescription = null, tint = RoseDark)
                                }
                            }
                            Column {
                                OutlinedButton(
                                    onClick = {
                                        newBookCoverPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                                ) {
                                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (newCoverPath == null) "Добавить обложку" else "Сменить обложку", fontSize = 11.sp)
                                }
                                if (newCoverPath != null) {
                                    TextButton(onClick = { newCoverPath = null }) {
                                        Text("Убрать", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        OutlinedTextField(newTitle, { newTitle = it }, label = { Text("Название") }, singleLine = true)
                        OutlinedTextField(newAuthor, { newAuthor = it }, label = { Text("Автор") }, singleLine = true)
                        OutlinedTextField(
                            value = newPages,
                            onValueChange = { newPages = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Количество страниц") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (newTitle.isNotBlank()) {
                            val cover = newCoverPath
                            scope.launch {
                                repository.addBook(
                                    title = newTitle,
                                    author = newAuthor,
                                    status = "Хочу прочитать",
                                    pages = newPages.toIntOrNull() ?: 0,
                                    current = 0,
                                    coverUrl = cover
                                )
                            }
                        }
                        newTitle = ""
                        newAuthor = ""
                        newPages = ""
                        newCoverPath = null
                        showAdd = false
                    }) { Text("Добавить") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        newCoverPath = null
                        showAdd = false
                    }) { Text("Отмена") }
                }
            )
        }

        editingBook?.let { book ->
            EditBookDialog(
                book = book,
                onDismiss = { editingBook = null },
                onSave = { title, author, status, pages, current, coverUrl ->
                    scope.launch {
                        repository.updateBook(book.id, title, author, status, pages, current, coverUrl)
                    }
                    editingBook = null
                },
                onDelete = {
                    scope.launch { repository.deleteBook(book.id) }
                    editingBook = null
                }
            )
        }

        if (showAuthDialog) {
            AuthDialog(
                authManager = authManager,
                onDismiss = { showAuthDialog = false },
                onAuthSuccess = {
                    val state = authManager.authState.value
                    if (state is AuthState.SignedIn) {
                        repository.startRealtimeSync(state.uid)
                    }
                }
            )
        }

        resolvingConflictBook?.let { conflictBook ->
            val remote = remember(conflictBook.id, conflictBook.conflictPayload) {
                repository.parseConflictSnapshot(conflictBook)
            }
            if (remote != null) {
                ConflictResolutionDialog(
                    book = conflictBook,
                    remote = remote,
                    onDismiss = { resolvingConflictBook = null },
                    onResolve = { strategy ->
                        scope.launch {
                            repository.resolveConflict(conflictBook.id, strategy)
                        }
                        resolvingConflictBook = null
                    }
                )
            } else {
                resolvingConflictBook = null
            }
        }
    }
}

@Composable
fun PageHeader(title: String, subtitle: String) {
    Column(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text(subtitle, color = RoseDark, fontSize = 13.sp)
    }
}

@Composable
fun SoftCard(
    color: Color = Color.White,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = color),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) { Column(Modifier.padding(18.dp), content = content) }
}

@Composable
fun HomeScreen(
    books: List<BookEntity>,
    sessions: List<ReadingSessionEntity>,
    onBookClick: (BookEntity) -> Unit,
    navigate: (String) -> Unit
) {
    val yearlyGoal = 12
    val readBooks = books.count { it.status == "Прочитано" }
    val totalPagesRead = books.sumOf { it.current }
    val zone = java.time.ZoneId.systemDefault()
    val todayStart = java.time.LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
    val todayMinutes = sessions.filter { it.startedAt >= todayStart }.sumOf { it.durationSeconds } / 60

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            PageHeader("Привет, читатель! ✿", "Твоё уютное пространство для книг")
            SoftCard(Rose.copy(alpha = .55f)) {
                Text("ТВОЯ ЦЕЛЬ НА ГОД", fontSize = 11.sp, color = RoseDark, fontWeight = FontWeight.Bold)
                Text("$yearlyGoal книг", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text("Ты на пути к своей большой истории")
                LinearProgressIndicator(
                    progress = { (readBooks.toFloat() / yearlyGoal).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    color = RoseDark,
                    trackColor = Color.White
                )
                Text("$readBooks из $yearlyGoal книг", fontSize = 12.sp, modifier = Modifier.align(Alignment.End))
            }
            Spacer(Modifier.height(10.dp))
            SectionTitle("Продолжить чтение", "Все книги") { navigate("Книги") }
        }
        items(books.filter { it.status == "Читаю" }, key = { it.id }) { book ->
            BookRow(book = book, onClick = { onBookClick(book) })
        }
        item {
            Spacer(Modifier.height(8.dp))
            SectionTitle("Твой читательский день", "Статистика") { navigate("Профиль") }
            SoftCard(Sage) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric("$totalPagesRead", "страниц")
                    Metric("$todayMinutes", "мин сегодня")
                    Metric("${books.size}", "книг всего")
                }
            }
            Spacer(Modifier.height(12.dp))
            SectionTitle("Может понравиться", "Подборка") { navigate("Книги") }
            SoftCard(Lilac) {
                Text("Книжная рекомендация ✨", fontWeight = FontWeight.Bold)
                Text("Нажми на любую книгу, чтобы обновить прочитанные страницы или статус чтения.", fontSize = 13.sp)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun SectionTitle(title: String, action: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(action, color = RoseDark, fontSize = 12.sp, modifier = Modifier.clickable { onClick() })
    }
}

@Composable
fun Metric(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 23.sp, color = RoseDark)
        Text(label, fontSize = 11.sp)
    }
}

@Composable
fun LibraryScreen(
    books: List<BookEntity>,
    authState: AuthState,
    isOnline: Boolean,
    syncState: SyncUiState,
    pendingCount: Int,
    conflictCount: Int,
    onBookClick: (BookEntity) -> Unit,
    onSyncNow: () -> Unit,
    onOpenAuth: () -> Unit,
    onOpenConflicts: () -> Unit
) {
    var filter by remember { mutableStateOf("Все") }
    val filters = listOf("Все", "Читаю", "Хочу прочитать", "Прочитано")
    Column {
        PageHeader("Моя библиотека", "${books.size} книг в твоей коллекции")
        SyncStatusBanner(
            authState = authState,
            isOnline = isOnline,
            syncState = syncState,
            pendingCount = pendingCount,
            conflictCount = conflictCount,
            onSyncNow = onSyncNow,
            onOpenAuth = onOpenAuth,
            onOpenConflicts = onOpenConflicts
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            filters.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text(f, fontSize = 10.sp) }
                )
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(books.filter { filter == "Все" || it.status == filter }, key = { it.id }) { book ->
                BookRow(book = book, onClick = { onBookClick(book) })
            }
        }
    }
}

@Composable
fun BookRow(book: BookEntity, onClick: () -> Unit) {
    SoftCard(modifier = Modifier.clickable { onClick() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(width = 56.dp, height = 76.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        when (book.status) {
                            "Читаю" -> Rose
                            "Прочитано" -> Sage
                            else -> Lilac
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                val model = resolveImageModel(book.coverUrl)
                if (model != null) {
                    AsyncImage(
                        model = model,
                        contentDescription = "Обложка ${book.title}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Rounded.MenuBook, contentDescription = null, tint = RoseDark, modifier = Modifier.size(28.dp))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(book.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    val (syncIcon, syncTint, syncDesc) = when (book.syncStatus) {
                        SyncStatus.SYNCED -> Triple(Icons.Rounded.CloudDone, Color(0xFF5D8A66), "Синхронизировано")
                        SyncStatus.CONFLICT -> Triple(Icons.Rounded.Warning, Color(0xFFC77700), "Конфликт")
                        else -> Triple(Icons.Rounded.CloudUpload, RoseDark, "Ожидает синхронизации")
                    }
                    Icon(
                        imageVector = syncIcon,
                        contentDescription = syncDesc,
                        tint = syncTint,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(book.author, fontSize = 12.sp, color = Color.Gray)
                Text(book.status, fontSize = 11.sp, color = RoseDark, modifier = Modifier.padding(top = 5.dp))
                if (book.pages > 0) {
                    LinearProgressIndicator(
                        progress = { (book.current.toFloat() / book.pages).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
                        color = RoseDark,
                        trackColor = Rose.copy(alpha = .3f)
                    )
                    Text("${book.current} / ${book.pages} страниц", fontSize = 10.sp)
                } else if (book.current > 0) {
                    Text("Прочитано страниц: ${book.current}", fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
fun TimerScreen(sessionDao: ReadingSessionDao) {
    var seconds by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var sessionStartedAt by remember { mutableLongStateOf(0L) }

    fun saveElapsed() {
        if (seconds > 0) scope.launch {
            sessionDao.insertSession(ReadingSessionEntity(durationSeconds = seconds, startedAt = sessionStartedAt))
        }
        seconds = 0
        sessionStartedAt = 0L
    }

    LaunchedEffect(running) {
        while (running) {
            delay(1000)
            seconds++
        }
    }

    Column(Modifier.fillMaxSize().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Время для чтения", "Каждая страница — маленькое путешествие")
        Spacer(Modifier.height(38.dp))
        Box(
            Modifier.size(230.dp).background(Rose.copy(alpha = .35f), RoundedCornerShape(120.dp)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.MenuBook, contentDescription = null, tint = RoseDark, modifier = Modifier.size(34.dp))
                Text("%02d:%02d".format(seconds / 60, seconds % 60), fontSize = 42.sp, fontWeight = FontWeight.Light)
                Text("минуты чтения", color = RoseDark, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(26.dp))
        Button(
            onClick = {
                if (running) {
                    running = false
                    saveElapsed()
                } else {
                    if (sessionStartedAt == 0L) sessionStartedAt = System.currentTimeMillis()
                    running = true
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = RoseDark)
        ) {
            Icon(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null)
            Text(if (running) "Завершить и сохранить" else "Начать чтение")
        }
        TextButton(onClick = { running = false; saveElapsed() }, enabled = seconds > 0) { Text("Сохранить сессию") }
        SoftCard(Sage) {
            Text("Важно", fontWeight = FontWeight.Bold)
            Text("Завершённое время чтения сохраняется в статистике. При завершении сессии данные записываются в базу.")
        }
    }
}

@Composable
fun DiaryScreen(diaryDao: DiaryDao) {
    val context = LocalContext.current
    val entries by diaryDao.observeEntries().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var newPhotoPath by remember { mutableStateOf<String?>(null) }
    var editingEntry by remember { mutableStateOf<DiaryEntryEntity?>(null) }

    val newPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = copyImageToInternalStorage(context, uri, "diary_photos")
                if (saved != null) newPhotoPath = saved
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        PageHeader("Мой дневник", "Мысли, впечатления, цитаты и фото")
        SoftCard(Rose.copy(alpha = .35f)) {
            Text("Новая заметка ✎", fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                minLines = 3,
                placeholder = { Text("Что запомнилось сегодня?") }
            )
            newPhotoPath?.let { path ->
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth()) {
                    AsyncImage(
                        model = File(path),
                        contentDescription = "Выбранное фото",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .clip(RoundedCornerShape(14.dp))
                    )
                    TextButton(
                        onClick = {
                            runCatching { File(path).delete() }
                            newPhotoPath = null
                        },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .background(Color.White.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                    ) { Text("Убрать", fontSize = 11.sp, color = RoseDark) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        newPhotoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (newPhotoPath == null) "Фото" else "Заменить", fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        val value = note.trim()
                        val photo = newPhotoPath
                        if (value.isNotEmpty() || photo != null) {
                            scope.launch {
                                diaryDao.insertEntry(DiaryEntryEntity(text = value, photoPath = photo))
                            }
                            note = ""
                            newPhotoPath = null
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = note.isNotBlank() || newPhotoPath != null,
                    colors = ButtonDefaults.buttonColors(containerColor = RoseDark)
                ) { Text("Сохранить") }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (entries.isEmpty()) {
            Text("Пока нет записей. Сохрани первую мысль или фото страницы ✨", color = Color.Gray)
        } else {
            Text("Твои записи", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries, key = { it.id }) { entry ->
                    SoftCard {
                        Text(
                            SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.getDefault()).format(Date(entry.createdAt)),
                            fontSize = 11.sp,
                            color = RoseDark
                        )
                        entry.photoPath?.let { path ->
                            val file = File(path)
                            if (file.exists()) {
                                Spacer(Modifier.height(8.dp))
                                AsyncImage(
                                    model = file,
                                    contentDescription = "Фото к записи",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(180.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                            }
                        }
                        if (entry.text.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(entry.text)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { editingEntry = entry }) {
                                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Редактировать", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        entry.photoPath?.let { runCatching { File(it).delete() } }
                                        diaryDao.deleteEntry(entry.id)
                                    }
                                }
                            ) { Text("Удалить", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    editingEntry?.let { entry ->
        EditDiaryEntryDialog(
            entry = entry,
            onDismiss = { editingEntry = null },
            onSave = { updatedText, updatedPhotoPath ->
                scope.launch {
                    if (entry.photoPath != null && entry.photoPath != updatedPhotoPath) {
                        runCatching { File(entry.photoPath).delete() }
                    }
                    diaryDao.updateEntry(
                        entry.copy(text = updatedText.trim(), photoPath = updatedPhotoPath)
                    )
                }
                editingEntry = null
            }
        )
    }
}

@Composable
private fun EditDiaryEntryDialog(
    entry: DiaryEntryEntity,
    onDismiss: () -> Unit,
    onSave: (text: String, photoPath: String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(entry.id) { mutableStateOf(entry.text) }
    var photoPath by remember(entry.id) { mutableStateOf(entry.photoPath) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = copyImageToInternalStorage(context, uri, "diary_photos")
                if (saved != null) photoPath = saved
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Редактировать запись") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Текст заметки") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                photoPath?.let { path ->
                    val file = File(path)
                    if (file.exists()) {
                        AsyncImage(
                            model = file,
                            contentDescription = "Фото к записи",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    ) {
                        Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (photoPath == null) "Добавить фото" else "Заменить фото", fontSize = 12.sp)
                    }
                    if (photoPath != null) {
                        TextButton(onClick = { photoPath = null }) {
                            Text("Убрать фото", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = text.isNotBlank() || photoPath != null,
                colors = ButtonDefaults.buttonColors(containerColor = RoseDark),
                onClick = { onSave(text, photoPath) }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun ProfileScreen(
    books: List<BookEntity>,
    sessions: List<ReadingSessionEntity>,
    authState: AuthState,
    isOnline: Boolean,
    syncState: SyncUiState,
    pendingCount: Int,
    conflictCount: Int,
    onOpenAuth: () -> Unit,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenConflicts: () -> Unit
) {
    val totalSeconds = sessions.sumOf { it.durationSeconds }
    val readBooks = books.count { it.status == "Прочитано" }
    val pagesRead = books.sumOf { it.current }
    val zone = java.time.ZoneId.systemDefault()
    val todayStart = java.time.LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
    val weekStart = java.time.LocalDate.now().minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
    val todaySeconds = sessions.filter { it.startedAt >= todayStart }.sumOf { it.durationSeconds }
    val weekSeconds = sessions.filter { it.startedAt >= weekStart }.sumOf { it.durationSeconds }
    val dailySeconds = (0..6).map { offset ->
        val day = java.time.LocalDate.now().minusDays((6 - offset).toLong())
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        sessions.filter { it.startedAt in start until end }.sumOf { it.durationSeconds }
    }
    val maxDaily = (dailySeconds.maxOrNull() ?: 0).coerceAtLeast(1)

    Column(Modifier.fillMaxSize()) {
        PageHeader("Профиль и статистика", "Аккаунт, синхронизация и прогресс")
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                SoftCard(Lilac) {
                    Text("Облачный аккаунт (Firebase)", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    when (authState) {
                        is AuthState.NotConfigured -> {
                            Text(
                                "Firebase ещё не подключён: добавь файл app/google-services.json из Firebase Console и выполни Gradle Sync.",
                                fontSize = 12.sp
                            )
                        }

                        is AuthState.SignedOut -> {
                            Text(
                                "Войди в аккаунт, чтобы синхронизировать библиотеку, статусы и страницы между устройствами.",
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = onOpenAuth,
                                colors = ButtonDefaults.buttonColors(containerColor = RoseDark)
                            ) {
                                Icon(Icons.Rounded.Login, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Войти или зарегистрироваться")
                            }
                        }

                        is AuthState.SignedIn -> {
                            Text(authState.displayName, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = RoseDark)
                            Text(authState.email, fontSize = 12.sp, color = Color.Gray)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = when {
                                    !isOnline -> "Статус: Офлайн · в очереди: $pendingCount"
                                    syncState.isSyncing -> "Статус: Идёт синхронизация…"
                                    conflictCount > 0 -> "Статус: Есть конфликты ($conflictCount)"
                                    pendingCount > 0 -> "Статус: Ожидают отправки ($pendingCount)"
                                    syncState.lastSyncedAt > 0L -> "Синхронизировано: " +
                                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(syncState.lastSyncedAt))
                                    else -> "Статус: Автосинхронизация активна"
                                },
                                fontSize = 12.sp
                            )
                            syncState.lastError?.let {
                                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onSyncNow,
                                    enabled = isOnline && !syncState.isSyncing,
                                    colors = ButtonDefaults.buttonColors(containerColor = RoseDark)
                                ) {
                                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Синхронизировать", fontSize = 12.sp)
                                }
                                OutlinedButton(onClick = onSignOut) {
                                    Text("Выйти", fontSize = 12.sp)
                                }
                            }
                            if (conflictCount > 0) {
                                Spacer(Modifier.height(6.dp))
                                TextButton(onClick = onOpenConflicts) {
                                    Text("Разрешить конфликты ($conflictCount)", color = RoseDark)
                                }
                            }
                        }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        SoftCard(Rose.copy(alpha = .45f)) {
                            Text("Прочитано книг", fontSize = 11.sp)
                            Text("$readBooks", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        SoftCard(Sage) {
                            Text("Прочитано страниц", fontSize = 11.sp)
                            Text("$pagesRead", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            item {
                SoftCard(Lilac) {
                    Text("Время чтения", fontWeight = FontWeight.Bold)
                    Text(
                        "${totalSeconds / 3600} ч ${(totalSeconds % 3600) / 60} мин",
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Bold,
                        color = RoseDark
                    )
                    Text("Сегодня: ${todaySeconds / 60} мин · За 7 дней: ${weekSeconds / 60} мин", fontSize = 12.sp)
                }
            }
            item {
                SoftCard {
                    Text("Активность за 7 дней", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth().height(120.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        dailySeconds.forEachIndexed { index, value ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom
                            ) {
                                Box(
                                    Modifier
                                        .width(25.dp)
                                        .height((90f * value / maxDaily).coerceAtLeast(if (value > 0) 5f else 3f).dp)
                                        .background(
                                            if (value > 0) RoseDark else Rose.copy(alpha = .35f),
                                            RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp)
                                        )
                                )
                                Text(
                                    java.time.LocalDate.now().minusDays((6 - index).toLong()).dayOfWeek
                                        .getDisplayName(java.time.format.TextStyle.SHORT, Locale("ru")),
                                    fontSize = 9.sp,
                                    color = Color.Gray
                                )
                            }
                        }
                    }
                }
            }
            item {
                SoftCard(Sage) {
                    Text("Твоя библиотека", fontWeight = FontWeight.Bold)
                    Text("Всего книг: ${books.size}")
                    Text("Читаешь сейчас: ${books.count { it.status == "Читаю" }}")
                    Text("В планах: ${books.count { it.status == "Хочу прочитать" }}")
                }
            }
            item {
                Text(
                    "Статистика рассчитывается по книгам и сохранённым сессиям таймера.",
                    fontSize = 11.sp,
                    color = Color.Gray
                )
            }
        }
    }
}
