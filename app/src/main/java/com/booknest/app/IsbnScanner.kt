package com.booknest.app

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.google.gson.annotations.SerializedName
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val GOOGLE_BOOKS_API_KEY = "AIzaSyAtVr7uDXTvmqcFzRnebHl9wAxRGYG1j0Q"

private data class GoogleBooksResponse(val items: List<GoogleBookItem>?)
private data class GoogleBookItem(val volumeInfo: GoogleVolumeInfo?)
private data class GoogleVolumeInfo(
    val title: String?, val authors: List<String>?, val description: String?,
    val pageCount: Int?, val imageLinks: GoogleImageLinks?
)
private data class GoogleImageLinks(val thumbnail: String?)

private data class OpenLibraryAuthor(val name: String?)
private data class OpenLibraryCover(val large: String?, val medium: String?, val small: String?)
private data class OpenLibraryBook(
    val title: String?,
    val authors: List<OpenLibraryAuthor>?,
    @SerializedName("number_of_pages") val numberOfPages: Int?,
    val cover: OpenLibraryCover?
)

private data class OpenLibrarySearchResponse(val docs: List<OpenLibraryDoc>?)
private data class OpenLibraryDoc(
    val title: String?,
    @SerializedName("author_name") val authorName: List<String>?,
    @SerializedName("number_of_pages_median") val pages: Int?,
    @SerializedName("cover_i") val coverId: Long?
)

data class ScannedBook(
    val isbn: String,
    val title: String,
    val author: String,
    val description: String,
    val pages: Int,
    val coverUrl: String?
)

private interface GoogleBooksService {
    @GET("volumes")
    suspend fun findByIsbn(
        @Query("q") query: String,
        @Query("key") apiKey: String
    ): GoogleBooksResponse
}

private interface OpenLibraryService {
    @GET("api/books")
    suspend fun findByIsbn(
        @Query("bibkeys") bibkeys: String,
        @Query("format") format: String = "json",
        @Query("jscmd") jscmd: String = "data"
    ): Map<String, OpenLibraryBook>

    @GET("search.json")
    suspend fun searchByIsbn(
        @Query("isbn") isbn: String,
        @Query("limit") limit: Int = 1
    ): OpenLibrarySearchResponse
}

private object BookLookupClient {
    val googleBooks: GoogleBooksService by lazy {
        Retrofit.Builder()
            .baseUrl("https://www.googleapis.com/books/v1/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GoogleBooksService::class.java)
    }

    val openLibrary: OpenLibraryService by lazy {
        Retrofit.Builder()
            .baseUrl("https://openlibrary.org/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenLibraryService::class.java)
    }
}

private suspend fun lookupBookByIsbn(code: String): ScannedBook? = withContext(Dispatchers.IO) {
    // 1. Google Books с API-ключом
    runCatching {
        val info = BookLookupClient.googleBooks
            .findByIsbn("isbn:$code", GOOGLE_BOOKS_API_KEY)
            .items?.firstOrNull()?.volumeInfo
        if (info?.title != null) {
            return@withContext ScannedBook(
                isbn = code,
                title = info.title,
                author = info.authors?.joinToString(", ") ?: "Автор не указан",
                description = info.description ?: "Описание отсутствует",
                pages = info.pageCount ?: 0,
                coverUrl = info.imageLinks?.thumbnail?.replace("http://", "https://")
            )
        }
    }

    // 2. Запасной поиск через Open Library (точный ISBN)
    runCatching {
        val key = "ISBN:$code"
        val info = BookLookupClient.openLibrary.findByIsbn(key)[key]
        if (info?.title != null) {
            val cover = info.cover?.large ?: info.cover?.medium ?: info.cover?.small
            return@withContext ScannedBook(
                isbn = code,
                title = info.title,
                author = info.authors?.mapNotNull { it.name }?.joinToString(", ")
                    ?.ifBlank { "Автор не указан" } ?: "Автор не указан",
                description = "Найдено в Open Library",
                pages = info.numberOfPages ?: 0,
                coverUrl = cover?.replace("http://", "https://")
            )
        }
    }

    // 3. Запасной поиск через Open Library Search
    runCatching {
        val doc = BookLookupClient.openLibrary.searchByIsbn(code).docs?.firstOrNull()
        if (doc?.title != null) {
            val cover = doc.coverId?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" }
            return@withContext ScannedBook(
                isbn = code,
                title = doc.title,
                author = doc.authorName?.joinToString(", ")?.ifBlank { "Автор не указан" } ?: "Автор не указан",
                description = "Найдено в Open Library",
                pages = doc.pages ?: 0,
                coverUrl = cover
            )
        }
    }

    null
}

@Composable
fun IsbnScannerScreen(onBookFound: (ScannedBook) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var isbn by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ScannedBook?>(null) }
    var notFound by remember { mutableStateOf(false) }
    var manualTitle by remember { mutableStateOf("") }
    var manualAuthor by remember { mutableStateOf("") }
    var manualPages by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Наведите камеру на штрихкод ISBN") }
    var searching by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(true) }
    val requested = remember { AtomicBoolean(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) { if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA) }

    Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Сканер ISBN", "Добавь книгу по штрихкоду")
        if (hasPermission) {
            Box(
                Modifier.fillMaxWidth().weight(1f).background(Color.Black, RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(factory = { ctx ->
                    val previewView = PreviewView(ctx)
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        val provider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                        val analysis = ImageAnalysis.Builder()
                            .setTargetResolution(Size(1280, 720))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        val scanner = BarcodeScanning.getClient()
                        val executor = Executors.newSingleThreadExecutor()
                        analysis.setAnalyzer(executor) { proxy ->
                            if (!scanning || requested.get()) {
                                proxy.close()
                                return@setAnalyzer
                            }
                            val media = proxy.image
                            if (media == null) {
                                proxy.close()
                                return@setAnalyzer
                            }
                            val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                            scanner.process(image).addOnSuccessListener { barcodes ->
                                val code = barcodes.firstOrNull {
                                    it.format == Barcode.FORMAT_EAN_13 || it.format == Barcode.FORMAT_EAN_8
                                }?.rawValue
                                if (code != null && code.length in 10..13 && requested.compareAndSet(false, true)) {
                                    isbn = code
                                    scanning = false
                                }
                            }.addOnCompleteListener { proxy.close() }
                        }
                        try {
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        } catch (_: Exception) {
                            message = "Не удалось запустить камеру"
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }, modifier = Modifier.fillMaxSize())
                Text(
                    "▢  Помести штрихкод в центр кадра",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
                )
            }
        } else {
            SoftCard(Rose.copy(alpha = .35f)) {
                Text("Для сканирования нужен доступ к камере.")
                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("Разрешить камеру")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(message, color = RoseDark)
        isbn?.let { code ->
            Text("ISBN: $code", style = MaterialTheme.typography.titleMedium)
            LaunchedEffect(code) {
                searching = true
                notFound = false
                message = "Ищем книгу в Google Books и Open Library…"
                val found = lookupBookByIsbn(code)
                if (found != null) {
                    result = found
                    message = "Книга найдена! Проверь данные перед добавлением."
                } else {
                    notFound = true
                    message = "Этого издания нет в открытых базах — введи название ниже:"
                }
                searching = false
            }
        }
        if (searching) CircularProgressIndicator(color = RoseDark)
        result?.let { book ->
            SoftCard(Sage) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    if (book.coverUrl != null) {
                        AsyncImage(
                            model = book.coverUrl,
                            contentDescription = "Обложка ${book.title}",
                            modifier = Modifier.width(76.dp).height(112.dp)
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(book.title, style = MaterialTheme.typography.titleMedium)
                        Text(book.author, color = RoseDark)
                    }
                }
                if (book.pages > 0) Text("${book.pages} страниц")
                Text(book.description.take(260), style = MaterialTheme.typography.bodySmall)
                Button(onClick = { onBookFound(book) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                    Text("Добавить в библиотеку")
                }
            }
        }
        if (notFound && isbn != null && !searching) {
            SoftCard(Lilac) {
                OutlinedTextField(
                    value = manualTitle,
                    onValueChange = { manualTitle = it },
                    label = { Text("Название книги") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = manualAuthor,
                        onValueChange = { manualAuthor = it },
                        label = { Text("Автор") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = manualPages,
                        onValueChange = { manualPages = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Страниц") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.width(100.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = manualTitle.isNotBlank(),
                    onClick = {
                        onBookFound(
                            ScannedBook(
                                isbn = isbn!!,
                                title = manualTitle.trim(),
                                author = manualAuthor.trim().ifBlank { "Автор не указан" },
                                description = "",
                                pages = manualPages.toIntOrNull() ?: 0,
                                coverUrl = null
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Добавить с этим ISBN") }
            }
        }
        if (isbn != null && !searching) {
            TextButton(onClick = {
                isbn = null
                result = null
                notFound = false
                manualTitle = ""
                manualAuthor = ""
                manualPages = ""
                requested.set(false)
                scanning = true
                message = "Наведите камеру на штрихкод ISBN"
            }) { Text("Сканировать ещё раз") }
        }
    }
}
