package app.telefy.cloud

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.documentfile.provider.DocumentFile
import java.io.File
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Canvas = Color(0xFFF4F3F0)
private val Blue = Color(0xFF4385F5)
private val Muted = Color(0xFF8D8D8B)
private val Ink = Color(0xFF080808)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TelefyApp() }
    }
}

private enum class Tab { Home, Files, Telegram, Search, More }

@Composable
private fun TelefyApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("telefy_storage", android.content.Context.MODE_PRIVATE) }
    var selected by remember { mutableStateOf(Tab.Home) }
    var phone by remember { mutableStateOf("") }
    val credentialStore = remember { TelegramApiCredentialsStore(context) }
    val apiId = BuildConfig.TELEGRAM_API_ID
    val apiHash = BuildConfig.TELEGRAM_API_HASH
    val apiConfigured = apiId.toIntOrNull()?.let { it > 0 } == true &&
        apiHash.matches(Regex("^[a-fA-F0-9]{32}$"))
    var countryCode by remember { mutableStateOf("+880") }
    val telegramAuthState = remember { mutableStateOf(TelegramAuthUiState()) }
    val telegramManager = remember { TelegramClientManager(context, credentialStore) { state -> telegramAuthState.value = state } }
    LaunchedEffect(apiId, apiHash) {
        if (apiConfigured) telegramManager.initialize(apiId, apiHash)
        else telegramAuthState.value = TelegramAuthUiState(
            TelegramAuthUiState.Stage.ERROR,
            "Telegram login is not configured in this app build. Please contact the app developer."
        )
    }
    var loginCode by remember { mutableStateOf("") }
    var twoStepPassword by remember { mutableStateOf("") }
    val uploadScope = rememberCoroutineScope()
    val cloudUploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            uploadScope.launch {
                val preparedFiles = mutableListOf<Pair<String, String>>()
                var preparationError: String? = null
                for (uri in uris) {
                    try {
                        val metadata = withContext(Dispatchers.IO) {
                            context.contentResolver.query(
                                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val displayName = cursor.getString(0)?.takeIf { it.isNotBlank() }
                                        ?: "upload_${System.currentTimeMillis()}"
                                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                    val expectedSize = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                                    displayName to expectedSize
                                } else null
                            } ?: ("upload_${System.currentTimeMillis()}" to -1L)
                        }
                        val name = metadata.first
                        val expectedSize = metadata.second
                        val localCopy = withContext(Dispatchers.IO) {
                            // Keep the byte-for-byte source in app files until TDLib confirms upload completion.
                            val uploadRoot = File(context.filesDir, "cloud_uploads").apply { mkdirs() }
                            // TDLib derives the Telegram document filename from the local source path.
                            // Give each upload a private directory so the actual basename remains unchanged,
                            // including spaces, Unicode characters, and the original extension.
                            val originalName = name.substringAfterLast('/').substringAfterLast('\\')
                                .takeIf { it.isNotBlank() && it != "." && it != ".." }
                                ?: "upload_${System.currentTimeMillis()}"
                            val uploadDir = File(uploadRoot, java.util.UUID.randomUUID().toString())
                            if (!uploadDir.mkdirs()) throw IllegalStateException("Could not prepare upload for $originalName.")
                            val destination = File(uploadDir, originalName)
                            try {
                                val copiedBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                                    destination.outputStream().use { output -> input.copyTo(output) }
                                } ?: throw IllegalStateException("Could not read $originalName.")
                                if (expectedSize >= 0L && copiedBytes != expectedSize) {
                                    throw IllegalStateException("File size changed while preparing $originalName. Please select it again.")
                                }
                                destination
                            } catch (error: Exception) {
                                destination.delete()
                                uploadDir.delete()
                                throw error
                            }
                        }
                        preparedFiles += localCopy.absolutePath to name
                    } catch (error: Exception) {
                        preparationError = error.message ?: "Could not prepare one of the selected files."
                    }
                }
                if (preparedFiles.isNotEmpty()) telegramManager.uploadFiles(preparedFiles)
                if (preparationError != null) {
                    telegramAuthState.value = telegramAuthState.value.copy(
                        message = if (preparedFiles.isEmpty()) preparationError!! else "Some files could not be prepared. ${preparedFiles.size} file(s) are queued for upload."
                    )
                }
            }
        }
    }
    var pendingExportPath by remember { mutableStateOf<String?>(null) }
    var pendingExportSize by remember { mutableStateOf(0L) }
    val cloudExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val sourcePath = pendingExportPath
        if (uri != null && sourcePath != null) {
            try {
                val source = File(sourcePath)
                val expectedSize = pendingExportSize
                if (!source.isFile || (expectedSize > 0L && source.length() != expectedSize)) {
                    throw IllegalStateException("Downloaded file is incomplete. Please download it again.")
                }
                val copiedBytes = source.inputStream().use { input ->
                    context.contentResolver.openOutputStream(uri)?.use { output -> input.copyTo(output) }
                        ?: throw IllegalStateException("Could not save file to the selected location.")
                }
                if (expectedSize > 0L && copiedBytes != expectedSize) {
                    throw IllegalStateException("Saved file size does not match the original. Please try again.")
                }
                telegramAuthState.value = telegramAuthState.value.copy(message = "Original file saved without compression.")
            } catch (error: Exception) {
                telegramAuthState.value = telegramAuthState.value.copy(message = error.message ?: "Could not export file.")
            }
        }
        pendingExportPath = null
        pendingExportSize = 0L
    }
    var rootUri by remember { mutableStateOf(prefs.getString("tree_uri", null)?.let(Uri::parse)) }
    var documents by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var folderStack by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var storageError by remember { mutableStateOf<String?>(null) }

    fun loadFolder(uri: Uri?) {
        if (uri == null) {
            documents = emptyList()
            return
        }
        val folder = DocumentFile.fromTreeUri(context, uri)
        if (folder == null || !folder.isDirectory) {
            storageError = "The selected folder is no longer available. Please choose it again."
            documents = emptyList()
        } else {
            documents = folder.listFiles().sortedWith(compareBy<DocumentFile>({ !it.isDirectory }, { it.name?.lowercase().orEmpty() }))
            storageError = null
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                rootUri = uri
                folderStack = listOf(uri)
                prefs.edit().putString("tree_uri", uri.toString()).apply()
                loadFolder(uri)
                selected = Tab.Files
            } catch (e: SecurityException) {
                storageError = "Folder access was not granted. Please select the folder again."
            }
        }
    }

    LaunchedEffect(rootUri) {
        folderStack = if (rootUri == null) emptyList() else listOf(rootUri!!)
        loadFolder(rootUri)
    }

    MaterialTheme(colorScheme = lightColorScheme(background = Canvas, surface = Color.White, primary = Ink, onBackground = Ink, onSurface = Ink)) {
        Box(Modifier.fillMaxSize().background(Canvas)) {
            Column(Modifier.fillMaxSize()) {
                when (selected) {
                    Tab.Home -> AccessHomeScreen(
                        hasFolder = rootUri != null,
                        onChooseFolder = { folderPicker.launch(rootUri) },
                        onConnect = { selected = Tab.Telegram },
                        error = storageError
                    )
                    Tab.Files -> LocalFilesScreen(
                        documents = documents,
                        hasFolder = rootUri != null,
                        currentFolderName = folderStack.lastOrNull()?.let { DocumentFile.fromTreeUri(context, it)?.name } ?: "Selected folder",
                        isAtRoot = folderStack.size <= 1,
                        onBack = {
                            if (folderStack.size > 1) {
                                folderStack = folderStack.dropLast(1)
                                loadFolder(folderStack.lastOrNull())
                            }
                        },
                        error = storageError,
                        onChooseFolder = { folderPicker.launch(rootUri) },
                        onRefresh = { loadFolder(folderStack.lastOrNull()) },
                        onOpen = { document ->
                            if (document.isDirectory) {
                                folderStack = folderStack + document.uri
                                loadFolder(document.uri)
                            } else try {
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(document.uri, context.contentResolver.getType(document.uri) ?: "*/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                storageError = "No app found to open this file."
                            }
                        }
                    )
                    Tab.Telegram -> if (telegramAuthState.value.stage == TelegramAuthUiState.Stage.AUTHORIZED) {
                        SavedMessagesScreen(
                            state = telegramAuthState.value,
                            onUpload = { cloudUploadPicker.launch(arrayOf("*/*")) },
                            onCreateFolder = { telegramManager.createFolder(it) },
                            onOpenFolder = { telegramManager.openFolder(it) },
                            onBackToSavedMessages = { telegramManager.openSavedMessagesFolder() },
                            onRefresh = { telegramManager.refreshSavedMessages() },
                            onLoadMore = { telegramManager.loadMoreSavedMessages() },
                            onDownload = { telegramManager.downloadCloudFile(it) },
                            onSaveToDevice = { file ->
                                pendingExportPath = file.downloadedPath
                                pendingExportSize = file.size
                                cloudExportPicker.launch(file.name)
                            },
                            onDelete = { telegramManager.deleteCloudFile(it) },
                            onDisconnect = {
                                telegramManager.logout()
                                loginCode = ""
                                twoStepPassword = ""
                                telegramAuthState.value = TelegramAuthUiState()
                            }
                        )
                    } else ConnectTelegramScreen(
                        apiConfigured = apiConfigured,
                        countryCode = countryCode,
                        onCountryCodeChange = { countryCode = it.filter { ch -> ch.isDigit() || ch == '+' }.take(5) },
                        phone = phone,
                        onPhoneChange = { phone = it.filter(Char::isDigit).take(15) },
                        authState = telegramAuthState.value,
                        loginCode = loginCode,
                        onLoginCodeChange = { loginCode = it.filter(Char::isDigit).take(10) },
                        twoStepPassword = twoStepPassword,
                        onTwoStepPasswordChange = { twoStepPassword = it },
                        onStartLogin = {
                            val fullPhone = "+" + countryCode.filter(Char::isDigit) + phone.filter(Char::isDigit)
                            telegramManager.startLogin(apiId, apiHash, fullPhone)
                        },
                        onSubmitCode = { telegramManager.submitCode(loginCode) },
                        onSubmitPassword = { telegramManager.submitPassword(twoStepPassword) },
                        onLogout = {
                            telegramManager.logout()
                            loginCode = ""
                            twoStepPassword = ""
                        },
                        onBack = { selected = Tab.Home }
                    )
                    Tab.Search -> SearchFilesScreen(
                        rootUri = rootUri,
                        onChooseFolder = { folderPicker.launch(rootUri) },
                        onOpen = { document ->
                            if (document.isDirectory) {
                                folderStack = folderStack + document.uri
                                loadFolder(document.uri)
                                selected = Tab.Files
                            } else try {
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(document.uri, context.contentResolver.getType(document.uri) ?: "*/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                storageError = "No app found to open this file."
                            }
                        }
                    )
                    Tab.More -> ToolsScreen(rootUri = rootUri, onChooseFolder = { folderPicker.launch(rootUri) })
                }
            }
            BottomPillBar(selected, { selected = it }, Modifier.align(Alignment.BottomCenter).padding(start = 26.dp, end = 26.dp, bottom = 24.dp))
        }
    }
}

@Composable
private fun AccessHomeScreen(
    hasFolder: Boolean,
    onChooseFolder: () -> Unit,
    onConnect: () -> Unit,
    error: String?
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp).padding(bottom = 126.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Spacer(Modifier.height(30.dp))
        Box(Modifier.size(156.dp).clip(RoundedCornerShape(38.dp)).background(Color(0xFFE2EBFF)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.FolderOpen, null, tint = Color(0xFF3478E5), modifier = Modifier.size(68.dp))
        }
        Spacer(Modifier.height(34.dp))
        Text(if (hasFolder) "Your files are ready" else "Access your files", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Text(
            if (hasFolder) "A folder on this device is connected. Open Files to browse its contents or choose another folder."
            else "Choose a folder to browse and manage files on this device. Android will ask you to grant access to that folder.",
            color = Muted, fontSize = 16.sp, lineHeight = 24.sp
        )
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = Color(0xFFB3261E), fontSize = 14.sp)
        }
        Spacer(Modifier.height(30.dp))
        Button(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth().height(64.dp), shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(containerColor = Ink)) {
            Text(if (hasFolder) "Change folder" else "Choose folder", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(14.dp))
        OutlinedButton(onClick = onConnect, modifier = Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(22.dp)) {
            Icon(Icons.Default.Send, null, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(10.dp))
            Text("Connect Telegram", fontSize = 17.sp, color = Ink)
        }
        Spacer(Modifier.height(18.dp))
        Text("Telefy Cloud only accesses the folder you select. You can change or revoke this access in Android settings.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun LocalFilesScreen(
    documents: List<DocumentFile>,
    hasFolder: Boolean,
    currentFolderName: String,
    isAtRoot: Boolean,
    onBack: () -> Unit,
    error: String?,
    onChooseFolder: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (DocumentFile) -> Unit
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hasFolder && !isAtRoot) IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back to parent folder") }
            Column(Modifier.weight(1f)) {
                Text("Files", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(if (hasFolder) "$currentFolderName · ${documents.size} items" else "No folder selected", color = Muted, fontSize = 14.sp, maxLines = 1)
            }
            IconButton(onClick = onRefresh, enabled = hasFolder) { Icon(Icons.Default.Refresh, "Refresh") }
            IconButton(onClick = onChooseFolder) { Icon(Icons.Default.CreateNewFolder, "Choose folder") }
        }
        if (error != null) {
            Text(error, color = Color(0xFFB3261E), fontSize = 14.sp, modifier = Modifier.padding(bottom = 12.dp))
        }
        if (!hasFolder) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.FolderOpen, null, tint = Muted, modifier = Modifier.size(54.dp))
                    Spacer(Modifier.height(14.dp))
                    Text("Choose a folder to get started", color = Muted)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onChooseFolder) { Text("Choose folder") }
                }
            }
        } else if (documents.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("This folder is empty", color = Muted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(documents, key = { it.uri.toString() }) { doc ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White)
                            .clickable { onOpen(doc) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (doc.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                            null, tint = if (doc.isDirectory) Blue else Muted, modifier = Modifier.size(28.dp)
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(doc.name ?: "Unnamed file", fontWeight = FontWeight.Medium, maxLines = 1)
                            Text(if (doc.isDirectory) "Folder" else formatFileSize(doc.length()), color = Muted, fontSize = 12.sp)
                        }
                        if (!doc.isDirectory) Icon(Icons.Default.OpenInNew, null, tint = Muted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFilesScreen(
    rootUri: Uri?,
    onChooseFolder: () -> Unit,
    onOpen: (DocumentFile) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }

    LaunchedEffect(rootUri, query) {
        val term = query.trim()
        if (rootUri == null || term.isBlank()) {
            results = emptyList()
            scanning = false
        } else {
            scanning = true
            results = withContext(Dispatchers.IO) {
                val found = mutableListOf<DocumentFile>()
                val root = DocumentFile.fromTreeUri(context, rootUri)
                fun walk(folder: DocumentFile, depth: Int) {
                    if (depth > 12 || found.size >= 300) return
                    folder.listFiles().forEach { item ->
                        val name = item.name.orEmpty()
                        if (name.contains(term, ignoreCase = true)) found.add(item)
                        if (item.isDirectory && found.size < 300) walk(item, depth + 1)
                    }
                }
                if (root != null) walk(root, 0)
                found
            }
            scanning = false
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)) {
        Text("Search", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 22.dp, bottom = 16.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search files and folders") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") }
            },
            shape = RoundedCornerShape(20.dp)
        )
        Spacer(Modifier.height(12.dp))
        if (rootUri == null) {
            Text("Choose a folder before searching your files.", color = Muted)
            Spacer(Modifier.height(12.dp))
            Button(onClick = onChooseFolder) { Text("Choose folder") }
        } else if (query.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Search, null, tint = Muted, modifier = Modifier.size(54.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Search your files", fontWeight = FontWeight.SemiBold)
                    Text("Find files and folders by name.", color = Muted, fontSize = 13.sp)
                }
            }
        } else if (scanning) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (results.isEmpty()) {
            Text("No files or folders match “$query”.", color = Muted)
        } else {
            Text("${results.size} results", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(results, key = { it.uri.toString() }) { item ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)
                            .clickable { onOpen(item) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(if (item.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null, tint = Blue)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.name ?: "Unnamed", fontWeight = FontWeight.Medium, maxLines = 1)
                            Text(if (item.isDirectory) "Folder" else formatFileSize(item.length()), color = Muted, fontSize = 12.sp)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = Muted)
                    }
                }
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 0) return "Unknown size"
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
private fun ConnectTelegramScreen(
    apiConfigured: Boolean,
    countryCode: String,
    onCountryCodeChange: (String) -> Unit,
    phone: String,
    onPhoneChange: (String) -> Unit,
    authState: TelegramAuthUiState,
    loginCode: String,
    onLoginCodeChange: (String) -> Unit,
    twoStepPassword: String,
    onTwoStepPasswordChange: (String) -> Unit,
    onStartLogin: () -> Unit,
    onSubmitCode: () -> Unit,
    onSubmitPassword: () -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 28.dp)
            .padding(bottom = 116.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", modifier = Modifier.size(28.dp)) }
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.size(112.dp).clip(RoundedCornerShape(30.dp)).background(Blue), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(54.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("Connect Telegram", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            "Connect your own Telegram account. Your files stay in your Telegram Saved Messages.",
            color = Muted, fontSize = 15.sp, lineHeight = 22.sp
        )
        Spacer(Modifier.height(22.dp))
        if (!apiConfigured) {
            Text(
                "Telegram login is unavailable because this app build has no API configuration. Please contact the app developer.",
                color = Color(0xFFB3261E), fontSize = 13.sp, lineHeight = 19.sp
            )
        }
        Spacer(Modifier.height(24.dp))
        Divider(color = Color(0xFFDDDCDA))
        Spacer(Modifier.height(18.dp))
        Text("Your Telegram account", modifier = Modifier.fillMaxWidth(), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = countryCode,
                onValueChange = onCountryCodeChange,
                modifier = Modifier.width(112.dp),
                singleLine = true,
                label = { Text("Code") },
                placeholder = { Text("+880") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                shape = RoundedCornerShape(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(
                value = phone,
                onValueChange = onPhoneChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Phone number") },
                placeholder = { Text("1712 345678") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                shape = RoundedCornerShape(18.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        Text("Enter your Telegram phone number. Telegram will send a login code to your signed-in devices.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
        Spacer(Modifier.height(16.dp))
        when (authState.stage) {
            TelegramAuthUiState.Stage.WAITING_FOR_CODE,
            TelegramAuthUiState.Stage.CHECKING_CODE -> {
                OutlinedTextField(
                    value = loginCode,
                    onValueChange = onLoginCodeChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Telegram login code") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(18.dp)
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onSubmitCode,
                    enabled = loginCode.isNotBlank() && authState.stage == TelegramAuthUiState.Stage.WAITING_FOR_CODE,
                    modifier = Modifier.fillMaxWidth().height(58.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink)
                ) {
                    Text(if (authState.stage == TelegramAuthUiState.Stage.CHECKING_CODE) "Verifying…" else "Verify code", color = Color.White, fontSize = 16.sp)
                }
            }
            TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD,
            TelegramAuthUiState.Stage.CHECKING_PASSWORD -> {
                OutlinedTextField(
                    value = twoStepPassword,
                    onValueChange = onTwoStepPasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Two-Step Verification password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = RoundedCornerShape(18.dp)
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onSubmitPassword,
                    enabled = twoStepPassword.isNotBlank() && authState.stage == TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD,
                    modifier = Modifier.fillMaxWidth().height(58.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink)
                ) {
                    Text(if (authState.stage == TelegramAuthUiState.Stage.CHECKING_PASSWORD) "Verifying…" else "Verify password", color = Color.White, fontSize = 16.sp)
                }
            }
            TelegramAuthUiState.Stage.AUTHORIZED -> {
                Text("Connected: " + authState.displayName.ifBlank { "Telegram account" }, color = Color(0xFF267A45), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)) {
                    Text("Disconnect Telegram", color = Ink)
                }
            }
            else -> {
                Button(
                    onClick = onStartLogin,
                    enabled = authState.stage != TelegramAuthUiState.Stage.CONNECTING &&
                        authState.stage != TelegramAuthUiState.Stage.SENDING_CODE &&
                        apiConfigured &&
                        phone.filter(Char::isDigit).length >= 7 &&
                        countryCode.filter(Char::isDigit).isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(58.dp),
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink)
                ) {
                    val buttonText = when (authState.stage) {
                        TelegramAuthUiState.Stage.CONNECTING -> "Connecting…"
                        TelegramAuthUiState.Stage.SENDING_CODE -> "Sending code…"
                        else -> "Send Telegram login code"
                    }
                    Text(buttonText, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (authState.message.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                authState.message,
                color = if (authState.stage == TelegramAuthUiState.Stage.ERROR) Color(0xFFB3261E)
                    else if (authState.stage == TelegramAuthUiState.Stage.AUTHORIZED) Color(0xFF267A45) else Muted,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        }
    }
}

@Composable
private fun SavedMessagesScreen(
    state: TelegramAuthUiState,
    onUpload: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onOpenFolder: (Long) -> Unit,
    onBackToSavedMessages: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onDownload: (Int) -> Unit,
    onSaveToDevice: (TelegramCloudFile) -> Unit,
    onDelete: (Long) -> Unit,
    onDisconnect: () -> Unit
) {
    var showCreateFolder by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    val activeFolder = state.folders.firstOrNull { it.chatId == state.activeFolderId }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (activeFolder != null) {
                IconButton(onClick = onBackToSavedMessages) { Icon(Icons.Default.ArrowBack, "Back to Saved Messages") }
            }
            Column(Modifier.weight(1f)) {
                Text("Telegram Cloud", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text(if (activeFolder != null) activeFolder.title else state.displayName.ifBlank { "Saved Messages" }, color = Muted, fontSize = 14.sp, maxLines = 1)
            }
            IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh cloud files") }
            IconButton(onClick = onDisconnect) { Icon(Icons.Default.Logout, "Disconnect Telegram") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onUpload, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = Ink)) {
                Icon(Icons.Default.CloudUpload, null)
                Spacer(Modifier.width(8.dp))
                Text("Upload files")
            }
            OutlinedButton(onClick = onRefresh, modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(18.dp)) {
                Icon(Icons.Default.Sync, null)
                Spacer(Modifier.width(8.dp))
                Text("Sync")
            }
        }
        OutlinedButton(
            onClick = { newFolderName = ""; showCreateFolder = true },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Icon(Icons.Default.CreateNewFolder, null)
            Spacer(Modifier.width(8.dp))
            Text("Create Folder")
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(state.message, color = if (state.message.contains("failed", true) || state.message.contains("could not", true)) Color(0xFFB3261E) else Muted, fontSize = 13.sp)
        }
        if (activeFolder == null) {
            Spacer(Modifier.height(14.dp))
            Text("Your Telegram groups & channels", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("Groups and channels created by your Telegram account", color = Muted, fontSize = 13.sp)
            if (state.folders.isEmpty()) {
                Text("No created groups or channels found yet. Tap Sync to check again, or create a private folder.", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                    state.folders.forEach { folder ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)
                                .clickable { onOpenFolder(folder.chatId) }.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Folder, null, tint = Blue, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(folder.title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(folder.kind, color = Muted, fontSize = 12.sp)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = Muted)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text("Saved Messages", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("Files stored in your own Telegram account", color = Muted, fontSize = 13.sp)
        } else {
            Spacer(Modifier.height(14.dp))
            Text(activeFolder.title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("Files and media stored in this Telegram ${activeFolder.kind.lowercase()}", color = Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(10.dp))
        if (state.cloudLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
        }
        if (state.cloudFiles.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Cloud, null, tint = Muted, modifier = Modifier.size(58.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(if (state.cloudLoading) "Loading your cloud files…" else if (activeFolder != null) "No media or documents in ${activeFolder.title}" else "No files found in Saved Messages", color = Muted)
                    Spacer(Modifier.height(6.dp))
                    Text(if (activeFolder != null) "Upload files here to store them in this ${activeFolder.kind.lowercase()}." else "Upload a file to store it in your Telegram account.", color = Muted, fontSize = 12.sp)
                    if (state.canLoadMore) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = onLoadMore, enabled = !state.cloudLoading) { Text("Load older messages") }
                    }
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                items(state.cloudFiles, key = { it.messageId }) { file ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Color.White).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.InsertDriveFile, null, tint = Blue, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(file.name, fontWeight = FontWeight.Medium, maxLines = 1)
                            Text(formatFileSize(file.size), color = Muted, fontSize = 12.sp)
                            if (file.progress in 1..99) {
                                Spacer(Modifier.height(5.dp))
                                LinearProgressIndicator(progress = { file.progress / 100f }, modifier = Modifier.fillMaxWidth())
                            } else if (file.progress == 100) {
                                Text("Downloaded", color = Color(0xFF267A45), fontSize = 11.sp)
                            }
                        }
                        if (file.progress == 100 && file.downloadedPath.isNotBlank()) {
                            IconButton(onClick = { onSaveToDevice(file) }) {
                                Icon(Icons.Default.SaveAlt, "Save to device")
                            }
                        } else {
                            IconButton(onClick = { onDownload(file.fileId) }, enabled = file.progress !in 1..99) {
                                Icon(if (file.progress in 1..99) Icons.Default.Downloading else Icons.Default.Download, "Download")
                            }
                        }
                        IconButton(onClick = { onDelete(file.messageId) }) {
                            Icon(Icons.Default.DeleteOutline, "Delete from Saved Messages", tint = Color(0xFFB3261E))
                        }
                    }
                }
                if (state.canLoadMore) {
                    item(key = "load_older_messages") {
                        OutlinedButton(
                            onClick = onLoadMore,
                            enabled = !state.cloudLoading,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        ) {
                            Text(if (state.cloudLoading) "Loading…" else "Load older messages")
                        }
                    }
                }
            }
        }
    }
    if (showCreateFolder) {
        AlertDialog(
            onDismissRequest = { showCreateFolder = false },
            title = { Text("Create private folder") },
            text = {
                Column {
                    Text("A new private Telegram group will be created for this folder.", color = Muted, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it.take(80) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Folder name") },
                        placeholder = { Text("e.g. Photos, Documents") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = newFolderName.trim()
                    if (name.isNotBlank()) onCreateFolder(name)
                    showCreateFolder = false
                }, enabled = newFolderName.isNotBlank()) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolder = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun PlaceholderScreen(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = Blue, modifier = Modifier.size(76.dp))
        Spacer(Modifier.height(24.dp))
        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(subtitle, color = Muted, fontSize = 17.sp)
    }
}

@Composable
private fun BottomPillBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(94.dp).clip(CircleShape).background(Color.White).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        NavItem(Tab.Home, selected, Icons.Default.Home, onSelect, showLabel = selected == Tab.Home)
        NavItem(Tab.Files, selected, Icons.Default.Folder, onSelect)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            IconButton(onClick = { onSelect(Tab.Telegram) }, modifier = Modifier.size(74.dp).clip(CircleShape).background(if (selected == Tab.Telegram) Ink else Color.Transparent)) {
                Icon(Icons.Default.Send, "Telegram", tint = if (selected == Tab.Telegram) Color.White else Color(0xFF2456A5), modifier = Modifier.size(30.dp))
            }
        }
        NavItem(Tab.Search, selected, Icons.Default.Search, onSelect)
        NavItem(Tab.More, selected, Icons.Default.GridView, onSelect)
    }
}

@Composable
private fun NavItem(tab: Tab, selected: Tab, icon: androidx.compose.ui.graphics.vector.ImageVector, onSelect: (Tab) -> Unit, showLabel: Boolean = false) {
    val active = tab == selected
    Surface(onClick = { onSelect(tab) }, shape = CircleShape, color = if (active) Ink else Color.Transparent) {
        Row(Modifier.padding(horizontal = if (active) 18.dp else 12.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, tab.name, tint = if (active) Color.White else Muted, modifier = Modifier.size(25.dp))
            if (active && showLabel) {
                Spacer(Modifier.width(9.dp))
                Text(if (tab == Tab.More) "Tools" else tab.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}
