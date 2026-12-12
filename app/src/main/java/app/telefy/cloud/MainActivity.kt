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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
                    Tab.Telegram -> ConnectTelegramScreen(phone, { phone = it }, { selected = Tab.Home })
                    Tab.Search -> PlaceholderScreen("Search", "Search in selected local folder", Icons.Default.Search)
                    Tab.More -> PlaceholderScreen("More", "Settings and preferences", Icons.Default.GridView)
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

private fun formatFileSize(bytes: Long): String {
    if (bytes < 0) return "Unknown size"
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
private fun ConnectTelegramScreen(phone: String, onPhoneChange: (String) -> Unit, onBack: () -> Unit) {
    // Compact, scroll-safe layout: keeps the complete form above the floating bottom bar.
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
        Spacer(Modifier.height(18.dp))
        Box(
            Modifier.size(132.dp).clip(RoundedCornerShape(34.dp)).background(Blue),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Cloud, null, tint = Color.White, modifier = Modifier.size(62.dp))
        }
        Spacer(Modifier.height(22.dp))
        Text("Connect Telegram", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(
            "Sign in to your own Telegram account. Telefy Cloud uses your Saved Messages as private cloud storage — your files stay in your account.",
            color = Muted, fontSize = 16.sp, lineHeight = 23.sp
        )
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(112.dp).height(72.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xFFEAE9E6)),
                contentAlignment = Alignment.Center
            ) {
                Text("🇧🇩  +880 ▾", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Phone number", fontSize = 14.sp, color = Ink)
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(22.dp))
                        .background(Canvas).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (phone.isEmpty()) Text("1712 345678", color = Muted, fontSize = 17.sp)
                    BasicTextField(
                        value = phone,
                        onValueChange = onPhoneChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 17.sp, color = Ink),
                        cursorBrush = SolidColor(Ink),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Type your number the normal way — no need to add +880. Telegram will send you a login code.",
            color = Muted, fontSize = 13.sp, lineHeight = 19.sp
        )
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = { },
            enabled = phone.filter(Char::isDigit).length >= 7,
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(22.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFD8D7D4),
                disabledContainerColor = Color(0xFFD8D7D4)
            )
        ) {
            Text("Send code", color = Color(0xFF777673), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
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
                Text(tab.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}
