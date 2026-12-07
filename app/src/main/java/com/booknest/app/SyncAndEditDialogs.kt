package com.booknest.app

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ConflictAmber = Color(0xFFFFE7C7)
private val ConflictText = Color(0xFF8C4A00)

internal suspend fun copyImageToInternalStorage(
    context: Context,
    uri: Uri,
    folderName: String
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val dir = File(context.filesDir, folderName).apply { mkdirs() }
        val file = File(dir, "img_${System.currentTimeMillis()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        } ?: return@runCatching null
        file.absolutePath
    }.getOrNull()
}

internal fun resolveImageModel(pathOrUrl: String?): Any? {
    if (pathOrUrl.isNullOrBlank()) return null
    return if (pathOrUrl.startsWith("/")) File(pathOrUrl) else pathOrUrl
}

@Composable
fun SyncStatusBanner(
    authState: AuthState,
    isOnline: Boolean,
    syncState: SyncUiState,
    pendingCount: Int,
    conflictCount: Int,
    onSyncNow: () -> Unit,
    onOpenAuth: () -> Unit,
    onOpenConflicts: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (conflictCount > 0) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenConflicts() },
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = ConflictAmber)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = ConflictText)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Конфликт синхронизации ($conflictCount)",
                            fontWeight = FontWeight.Bold,
                            color = ConflictText,
                            fontSize = 13.sp
                        )
                        Text(
                            "Книга изменена на другом устройстве. Нажми, чтобы выбрать версию.",
                            color = ConflictText,
                            fontSize = 11.sp
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = ConflictText)
                }
            }
        }

        val (bgColor, icon, title, subtitle, actionLabel, onAction) = when {
            authState is AuthState.NotConfigured -> SyncBannerData(
                bgColor = Lilac,
                icon = Icons.Rounded.CloudOff,
                title = "Локальный режим",
                subtitle = "Добавь app/google-services.json для синхронизации Firebase",
                actionLabel = null,
                onAction = {}
            )

            authState is AuthState.SignedOut -> SyncBannerData(
                bgColor = Lilac,
                icon = Icons.Rounded.AccountCircle,
                title = "Синхронизация выключена",
                subtitle = "Войди в аккаунт, чтобы сохранять библиотеку в облаке",
                actionLabel = "Войти",
                onAction = onOpenAuth
            )

            !isOnline -> SyncBannerData(
                bgColor = Rose.copy(alpha = 0.45f),
                icon = Icons.Rounded.CloudOff,
                title = "Офлайн-режим",
                subtitle = if (pendingCount > 0) {
                    "Ожидают отправки: $pendingCount · синхронизируются при появлении сети"
                } else {
                    "Все изменения сохраняются локально"
                },
                actionLabel = null,
                onAction = {}
            )

            syncState.isSyncing -> SyncBannerData(
                bgColor = Sage,
                icon = Icons.Rounded.CloudSync,
                title = "Синхронизация…",
                subtitle = "Обновляем книги и прогресс чтения",
                actionLabel = null,
                onAction = {}
            )

            else -> {
                val timeLabel = if (syncState.lastSyncedAt > 0L) {
                    "Обновлено в " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(syncState.lastSyncedAt))
                } else {
                    "Автосинхронизация активна"
                }
                val sub = when {
                    syncState.lastError != null -> syncState.lastError
                    pendingCount > 0 -> "В очереди на отправку: $pendingCount"
                    else -> timeLabel
                }
                SyncBannerData(
                    bgColor = Sage,
                    icon = if (pendingCount > 0) Icons.Rounded.CloudUpload else Icons.Rounded.CloudDone,
                    title = if (pendingCount > 0) "Есть несинхронизированные правки" else "Облако синхронизировано",
                    subtitle = sub,
                    actionLabel = "Обновить",
                    onAction = onSyncNow
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = bgColor)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(icon, contentDescription = null, tint = RoseDark)
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Ink)
                    Text(subtitle, fontSize = 11.sp, color = Ink.copy(alpha = 0.78f))
                }
                if (actionLabel != null) {
                    TextButton(onClick = onAction) {
                        Text(actionLabel, color = RoseDark, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private data class SyncBannerData(
    val bgColor: Color,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val subtitle: String,
    val actionLabel: String?,
    val onAction: () -> Unit
)

@Composable
fun AuthDialog(
    authManager: AuthManager,
    onDismiss: () -> Unit,
    onAuthSuccess: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isRegisterMode by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        title = { Text(if (isRegisterMode) "Регистрация в BookNest" else "Вход в BookNest") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Войди через Firebase, чтобы синхронизировать библиотеку, статусы и страницы между устройствами.",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
                if (isRegisterMode) {
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Имя (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it; errorMessage = null },
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorMessage = null },
                    label = { Text("Пароль") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                infoMessage?.let { Text(it, color = RoseDark, fontSize = 12.sp) }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(
                        enabled = !loading,
                        onClick = {
                            isRegisterMode = !isRegisterMode
                            errorMessage = null
                            infoMessage = null
                        }
                    ) {
                        Text(if (isRegisterMode) "Уже есть аккаунт" else "Создать аккаунт", fontSize = 12.sp)
                    }
                    if (!isRegisterMode) {
                        TextButton(
                            enabled = !loading && email.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    loading = true
                                    errorMessage = null
                                    val res = authManager.sendPasswordReset(email)
                                    loading = false
                                    res.onSuccess {
                                        infoMessage = "Письмо для сброса пароля отправлено на $email."
                                    }.onFailure {
                                        errorMessage = it.message
                                    }
                                }
                            }
                        ) {
                            Text("Забыли пароль?", fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !loading && email.isNotBlank() && password.length >= 6,
                colors = ButtonDefaults.buttonColors(containerColor = RoseDark),
                onClick = {
                    scope.launch {
                        loading = true
                        errorMessage = null
                        infoMessage = null
                        val result = if (isRegisterMode) {
                            authManager.register(email, password, displayName)
                        } else {
                            authManager.signIn(email, password)
                        }
                        loading = false
                        result.onSuccess {
                            onAuthSuccess()
                            onDismiss()
                        }.onFailure {
                            errorMessage = it.message
                        }
                    }
                }
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                } else {
                    Text(if (isRegisterMode) "Зарегистрироваться" else "Войти")
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !loading, onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun EditBookDialog(
    book: BookEntity,
    onDismiss: () -> Unit,
    onSave: (title: String, author: String, status: String, pages: Int, current: Int, coverUrl: String?) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember(book.id) { mutableStateOf(book.title) }
    var author by remember(book.id) { mutableStateOf(book.author) }
    var status by remember(book.id) { mutableStateOf(book.status) }
    var pagesText by remember(book.id) { mutableStateOf(if (book.pages > 0) book.pages.toString() else "") }
    var currentText by remember(book.id) { mutableStateOf(book.current.toString()) }
    var coverUrl by remember(book.id) { mutableStateOf(book.coverUrl) }
    val statuses = listOf("Хочу прочитать", "Читаю", "Прочитано")

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = copyImageToInternalStorage(context, uri, "book_covers")
                if (saved != null) coverUrl = saved
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Редактировать книгу") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 64.dp, height = 88.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Lilac),
                        contentAlignment = Alignment.Center
                    ) {
                        val model = resolveImageModel(coverUrl)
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
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = {
                                coverPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        ) {
                            Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (coverUrl == null) "Добавить обложку" else "Сменить обложку", fontSize = 11.sp)
                        }
                        if (coverUrl != null) {
                            TextButton(onClick = { coverUrl = null }) {
                                Text("Убрать обложку", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it },
                    label = { Text("Автор") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Статус чтения", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = RoseDark)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    statuses.forEach { s ->
                        FilterChip(
                            selected = status == s,
                            onClick = {
                                status = s
                                val total = pagesText.toIntOrNull() ?: 0
                                if (s == "Прочитано" && total > 0) {
                                    currentText = total.toString()
                                }
                            },
                            label = { Text(s, fontSize = 10.sp) }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = currentText,
                        onValueChange = { currentText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Прочитано стр.") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = pagesText,
                        onValueChange = { pagesText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Всего стр.") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val total = pagesText.toIntOrNull() ?: 0
                            val cur = (currentText.toIntOrNull() ?: 0) + 10
                            val next = if (total > 0) cur.coerceAtMost(total) else cur
                            currentText = next.toString()
                            if (status == "Хочу прочитать") status = "Читаю"
                            if (total > 0 && next >= total) status = "Прочитано"
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("+10 стр.", fontSize = 11.sp) }

                    OutlinedButton(
                        onClick = {
                            val total = pagesText.toIntOrNull() ?: 0
                            val cur = (currentText.toIntOrNull() ?: 0) + 25
                            val next = if (total > 0) cur.coerceAtMost(total) else cur
                            currentText = next.toString()
                            if (status == "Хочу прочитать") status = "Читаю"
                            if (total > 0 && next >= total) status = "Прочитано"
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("+25 стр.", fontSize = 11.sp) }
                }

                TextButton(
                    onClick = onDelete,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Удалить книгу")
                }
            }
        },
        confirmButton = {
            Button(
                colors = ButtonDefaults.buttonColors(containerColor = RoseDark),
                onClick = {
                    onSave(
                        title,
                        author,
                        status,
                        pagesText.toIntOrNull() ?: 0,
                        currentText.toIntOrNull() ?: 0,
                        coverUrl
                    )
                }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun ConflictResolutionDialog(
    book: BookEntity,
    remote: RemoteBookSnapshot,
    onDismiss: () -> Unit,
    onResolve: (ConflictResolutionStrategy) -> Unit
) {
    val formatter = remember { SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Конфликт изменений") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Эта книга была изменена локально (офлайн) и одновременно на другом устройстве. Выбери, какую версию оставить:",
                    fontSize = 12.sp,
                    color = Color.Gray
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Rose.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text("На этом устройстве", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = RoseDark)
                    Text("${book.title} — ${book.author}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("Статус: ${book.status}", fontSize = 12.sp)
                    Text("Прогресс: ${book.current} / ${book.pages} стр.", fontSize = 12.sp)
                    if (book.updatedAt > 0L) {
                        Text("Изменено: ${formatter.format(Date(book.updatedAt))}", fontSize = 10.sp, color = Color.Gray)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Sage, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text("В облаке (другое устройство)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = RoseDark)
                    Text("${remote.title} — ${remote.author}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("Статус: ${remote.status}", fontSize = 12.sp)
                    Text("Прогресс: ${remote.current} / ${remote.pages} стр.", fontSize = 12.sp)
                    if (remote.updatedAt > 0L) {
                        Text("Изменено: ${formatter.format(Date(remote.updatedAt))}", fontSize = 10.sp, color = Color.Gray)
                    }
                }

                Button(
                    onClick = { onResolve(ConflictResolutionStrategy.MERGE_PROGRESS) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RoseDark)
                ) { Text("Объединить (макс. прогресс)") }

                OutlinedButton(
                    onClick = { onResolve(ConflictResolutionStrategy.KEEP_LOCAL) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Оставить локальную версию") }

                OutlinedButton(
                    onClick = { onResolve(ConflictResolutionStrategy.USE_CLOUD) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Взять версию из облака") }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Позже") }
        }
    )
}
