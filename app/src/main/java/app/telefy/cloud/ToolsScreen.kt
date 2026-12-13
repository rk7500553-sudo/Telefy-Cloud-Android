package app.telefy.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.core.content.FileProvider
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private data class ToolEntry(val file: DocumentFile, val relativePath: String)
private data class ToolRow(val title: String, val subtitle: String, val icon: ImageVector, val action: String)

@Composable
fun ToolsScreen(rootUri: Uri?, onChooseFolder: () -> Unit) {
    val context = LocalContext.current
    var page by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<ToolEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var downloadsUri by remember { mutableStateOf<Uri?>(null) }
    var trashRefresh by remember { mutableIntStateOf(0) }
    val settingsPrefs = remember { context.getSharedPreferences("telefy_tool_settings", Context.MODE_PRIVATE) }
    var includeHiddenStorage by remember { mutableStateOf(settingsPrefs.getBoolean("include_hidden_storage", false)) }
    var showFullPaths by remember { mutableStateOf(settingsPrefs.getBoolean("show_full_paths", true)) }

    fun scan(includeHidden: Boolean = true): List<ToolEntry> {
        val root = rootUri?.let { DocumentFile.fromTreeUri(context, it) } ?: return emptyList()
        val result = mutableListOf<ToolEntry>()
        fun walk(dir: DocumentFile, prefix: String, depth: Int) {
            if (depth > 12) return
            dir.listFiles().forEach { child ->
                val name = child.name ?: return@forEach
                if (!includeHidden && name.startsWith(".")) return@forEach
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                if (child.isDirectory) walk(child, rel, depth + 1) else result.add(ToolEntry(child, rel))
            }
        }
        walk(root, "", 0)
        return result
    }

    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destUri ->
        val zipUri = context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).getString("pending_zip", null)?.let(Uri::parse)
        if (destUri != null && zipUri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(destUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val dest = DocumentFile.fromTreeUri(context, destUri) ?: error("Destination folder is unavailable.")
                var count = 0
                context.contentResolver.openInputStream(zipUri)?.use { raw ->
                    ZipInputStream(raw).use { zis ->
                        while (true) {
                            val entry = zis.nextEntry ?: break
                            val clean = entry.name.replace('\\', '/')
                            val parts = clean.split('/').filter { it.isNotBlank() && it != "." }
                            require(!clean.startsWith("/") && parts.none { it == ".." }) { "Unsafe archive path rejected." }
                            if (parts.isNotEmpty()) {
                                var parent = dest
                                parts.dropLast(1).forEach { segment ->
                                    parent = parent.findFile(segment)?.takeIf { it.isDirectory } ?: parent.createDirectory(segment)
                                    ?: error("Could not create folder $segment")
                                }
                                if (entry.isDirectory) {
                                    parent.findFile(parts.last()) ?: parent.createDirectory(parts.last())
                                } else {
                                    val out = parent.createFile("application/octet-stream", parts.last()) ?: error("Could not create ${parts.last()}")
                                    context.contentResolver.openOutputStream(out.uri)?.use { output -> zis.copyTo(output) }
                                        ?: error("Could not write extracted file.")
                                    count++
                                }
                            }
                            zis.closeEntry()
                        }
                    }
                } ?: error("Could not read ZIP archive.")
                status = "Extracted $count files successfully."
            } catch (e: Exception) {
                status = "Extraction failed: ${e.message ?: "Unknown error"}"
            } finally {
                context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).edit().remove("pending_zip").apply()
            }
        }
    }
    val extractPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { zipUri ->
        if (zipUri != null) {
            status = "Choose a destination folder to extract the archive."
            // The selected archive is kept until the destination picker returns.
            context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).edit().putString("pending_zip", zipUri.toString()).apply()
            destinationPicker.launch(null)
        }
    }
    val createZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { outUri ->
        if (outUri != null) {
            try {
                val encoded = context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).getString("zip_uris", "").orEmpty()
                val uris = encoded.split("|").filter { it.isNotBlank() }.map { Uri.parse(Uri.decode(it)) }
                context.contentResolver.openOutputStream(outUri)?.use { raw ->
                    ZipOutputStream(raw).use { zos ->
                        uris.forEachIndexed { index, uri ->
                            val name = displayName(context, uri) ?: "file_${index + 1}"
                            zos.putNextEntry(ZipEntry(name))
                            context.contentResolver.openInputStream(uri)?.use { it.copyTo(zos) } ?: error("Could not read $name")
                            zos.closeEntry()
                        }
                    }
                } ?: error("Could not create ZIP file.")
                status = "Created ZIP archive with ${uris.size} files."
            } catch (e: Exception) {
                status = "Compression failed: ${e.message ?: "Unknown error"}"
            } finally {
                context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).edit().remove("zip_uris").apply()
            }
        }
    }
    val compressPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            context.getSharedPreferences("telefy_tools", Context.MODE_PRIVATE).edit()
                .putString("zip_uris", uris.joinToString("|") { Uri.encode(it.toString()) }).apply()
            createZipPicker.launch("telefy_archive.zip")
        }
    }
    val downloadsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                downloadsUri = uri
                page = "Downloads"
            } catch (_: Exception) { status = "Could not access that folder." }
        }
    }

    val rows = listOf(
        ToolRow("Storage analyzer", "See used space, file types and the largest files", Icons.Default.DonutLarge, "Storage analyzer"),
        ToolRow("Large files", "Files over 50 MB, biggest first", Icons.Default.InsertDriveFile, "Large files"),
        ToolRow("Duplicates", "Find identical copies taking extra space", Icons.Default.ContentCopy, "Duplicates"),
        ToolRow("Recycle bin", "Restore or permanently delete files removed here", Icons.Default.Delete, "Recycle bin"),
        ToolRow("Downloads", "Open your Downloads folder", Icons.Default.Download, "Downloads"),
        ToolRow("Hidden files", "Dot-files and hidden folders", Icons.Default.VisibilityOff, "Hidden files"),
        ToolRow("Compress", "Create ZIP archives from selected files", Icons.Default.Archive, "Compress"),
        ToolRow("Extract", "Unpack ZIP archives into a folder", Icons.Default.Unarchive, "Extract"),
        ToolRow("Apps", "Installed apps, app info and APK sharing", Icons.Default.Android, "Apps"),
        ToolRow("Settings", "Manage file visibility and deletion preferences", Icons.Default.Settings, "Settings")
    )

    fun openTool(action: String) {
        status = null
        page = action
        when (action) {
            "Large files" -> { busy = true; entries = scan().filter { it.file.length() >= 50L * 1024L * 1024L }.sortedByDescending { it.file.length() }; busy = false }
            "Duplicates" -> {
                busy = true
                val groups = scan().mapNotNull { entry ->
                    sha256(context, entry.file.uri)?.let { hash -> (entry.file.length().toString() + ":" + hash) to entry }
                }.groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }
                entries = groups.flatten().sortedBy { it.relativePath }
                busy = false
            }
            "Hidden files" -> { busy = true; entries = scan(true).filter { it.relativePath.split('/').any { part -> part.startsWith(".") } }; busy = false }
            "Storage analyzer" -> { busy = true; entries = scan(includeHiddenStorage).sortedByDescending { it.file.length() }; busy = false }
            "Downloads" -> if (downloadsUri == null) downloadsPicker.launch(null)
            "Compress" -> compressPicker.launch(arrayOf("*/*"))
            "Extract" -> extractPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            "Recycle bin", "Apps", "Settings" -> Unit
        }
    }

    if (page == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)) {
            Text("Storage", fontSize = 18.sp, color = Color(0xFF858581), modifier = Modifier.padding(top = 22.dp, bottom = 16.dp, start = 8.dp))
            ToolCard(rows.take(1), ::openTool)
            Text("Clean up", fontSize = 18.sp, color = Color(0xFF858581), modifier = Modifier.padding(top = 22.dp, bottom = 16.dp, start = 8.dp))
            ToolCard(rows.drop(1).take(3), ::openTool)
            Text("Files", fontSize = 18.sp, color = Color(0xFF858581), modifier = Modifier.padding(top = 22.dp, bottom = 16.dp, start = 8.dp))
            ToolCard(rows.drop(4).take(5), ::openTool)
            Text("Preferences", fontSize = 18.sp, color = Color(0xFF858581), modifier = Modifier.padding(top = 22.dp, bottom = 16.dp, start = 8.dp))
            ToolCard(rows.takeLast(1), ::openTool)
            if (status != null) Text(status!!, color = Color(0xFF267A45), modifier = Modifier.padding(12.dp))
        }
    } else {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).padding(bottom = 124.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = null; status = null }) { Icon(Icons.Default.ArrowBack, "Back") }
                Text(page!!, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (page in listOf("Large files", "Duplicates", "Hidden files")) IconButton(onClick = { openTool(page!!) }) { Icon(Icons.Default.Refresh, "Rescan") }
            }
            when (page) {
                "Large files", "Duplicates", "Hidden files" -> {
                    if (rootUri == null) {
                        Text("Choose a folder first to scan your files.", color = Color.Gray)
                        Button(onClick = onChooseFolder) { Text("Choose folder") }
                    } else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (entries.isEmpty()) Text("No matching files found.", color = Color.Gray)
                    else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.file.uri.toString() }) { entry ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White).padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.InsertDriveFile, null, tint = Color(0xFF4385F5))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(entry.file.name ?: entry.relativePath, maxLines = 1, fontWeight = FontWeight.Medium)
                                    Text(if (showFullPaths) "${formatToolSize(entry.file.length())} · ${entry.relativePath}" else formatToolSize(entry.file.length()), color = Color.Gray, fontSize = 12.sp, maxLines = 2)
                                }
                                IconButton(onClick = {
                                    try {
                                        val trash = File(context.filesDir, "recycle_bin").apply { mkdirs() }
                                        val safeName = "${System.currentTimeMillis()}_${(entry.file.name ?: "file").replace(Regex("[^A-Za-z0-9._-]"), "_")}"
                                        val saved = File(trash, safeName)
                                        context.contentResolver.openInputStream(entry.file.uri)?.use { input -> saved.outputStream().use { input.copyTo(it) } }
                                            ?: error("Cannot read this file.")
                                        if (!entry.file.delete()) { saved.delete(); error("Android could not remove the original file.") }
                                        entries = entries.filterNot { it.file.uri == entry.file.uri }
                                        status = "Moved to Recycle bin. Restore it from there if needed."
                                        trashRefresh++
                                    } catch (e: Exception) { status = "Could not move file: ${e.message}" }
                                }) { Icon(Icons.Default.DeleteOutline, "Move to Recycle bin", tint = Color(0xFFB3261E)) }
                            }
                        }
                    }
                }
                "Storage analyzer" -> {
                    if (rootUri == null) {
                        Text("Choose a folder to analyze its storage.", color = Color.Gray)
                        Button(onClick = onChooseFolder) { Text("Choose folder") }
                    } else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else {
                        val totalBytes = entries.sumOf { it.file.length().coerceAtLeast(0L) }
                        val categories = entries.groupBy {
                            it.file.name?.substringAfterLast('.', "")?.takeIf { ext -> ext.isNotBlank() }?.uppercase() ?: "NO EXTENSION"
                        }.mapValues { group -> group.value.sumOf { it.file.length().coerceAtLeast(0L) } }
                            .toList().sortedByDescending { it.second }
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color.White).padding(18.dp)) {
                            Text("Selected folder usage", color = Color.Gray, fontSize = 13.sp)
                            Text(formatToolSize(totalBytes), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            Text("${entries.size} files scanned", color = Color.Gray, fontSize = 13.sp)
                            HorizontalDivider(Modifier.padding(vertical = 14.dp))
                            Text("Space by file type", fontWeight = FontWeight.SemiBold)
                            categories.take(12).forEach { (extension, bytes) ->
                                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(extension, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                        Text(formatToolSize(bytes), color = Color.Gray, fontSize = 12.sp)
                                    }
                                    LinearProgressIndicator(
                                        progress = { if (totalBytes > 0L) bytes.toFloat() / totalBytes.toFloat() else 0f },
                                        modifier = Modifier.fillMaxWidth().padding(top = 5.dp)
                                    )
                                }
                            }
                            if (categories.isEmpty()) Text("No files found.", color = Color.Gray)
                        }
                        Text("Largest files", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
                        entries.take(10).forEach { entry ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.InsertDriveFile, null, tint = Color(0xFF4385F5))
                                Spacer(Modifier.width(10.dp))
                                Text(entry.file.name ?: entry.relativePath, modifier = Modifier.weight(1f), maxLines = 1)
                                Text(formatToolSize(entry.file.length()), color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                    }
                }
                "Settings" -> {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color.White).padding(18.dp)) {
                        Text("File management", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Include hidden files in storage analysis", fontWeight = FontWeight.Medium)
                                Text("Include dot-files and hidden folders when calculating folder usage.", color = Color.Gray, fontSize = 12.sp)
                            }
                            Switch(checked = includeHiddenStorage, onCheckedChange = {
                                includeHiddenStorage = it
                                settingsPrefs.edit().putBoolean("include_hidden_storage", it).apply()
                            })
                        }
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Show full file paths", fontWeight = FontWeight.Medium)
                                Text("Display the folder path under each scan result.", color = Color.Gray, fontSize = 12.sp)
                            }
                            Switch(checked = showFullPaths, onCheckedChange = {
                                showFullPaths = it
                                settingsPrefs.edit().putBoolean("show_full_paths", it).apply()
                            })
                        }
                    }
                }
                "Downloads" -> {
                    val dir = downloadsUri?.let { DocumentFile.fromTreeUri(context, it) }
                    if (dir == null) {
                        Text("Select your Downloads folder to browse it.")
                        Button(onClick = { downloadsPicker.launch(null) }) { Text("Choose Downloads folder") }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${dir.listFiles().size} items", color = Color.Gray)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { downloadsPicker.launch(downloadsUri) }) { Text("Change folder") }
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(dir.listFiles().toList(), key = { it.uri.toString() }) { f ->
                                Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(14.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (f.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null, tint = Color(0xFF4385F5))
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) { Text(f.name ?: "Unnamed"); Text(if (f.isDirectory) "Folder" else formatToolSize(f.length()), color = Color.Gray, fontSize = 12.sp) }
                                    IconButton(onClick = { openDocument(context, f.uri, f.type) }) { Icon(Icons.Default.OpenInNew, "Open") }
                                }
                            }
                        }
                    }
                }
                "Compress" -> Text("Select files in Android's file picker. A ZIP archive will be saved to the location you choose.", color = Color.Gray)
                "Extract" -> Text("Choose a ZIP archive, then choose the destination folder. Unsafe paths in archives are rejected.", color = Color.Gray)
                "Recycle bin" -> RecycleBinPage(rootUri, trashRefresh) { trashRefresh++ }
                "Apps" -> InstalledAppsPage()
            }
            if (status != null) Text(status!!, color = Color(0xFF267A45), modifier = Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
private fun ToolCard(rows: List<ToolRow>, onClick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color.White).padding(horizontal = 18.dp)) {
        rows.forEachIndexed { index, item ->
            Row(Modifier.fillMaxWidth().heightIn(min = 92.dp).clickable { onClick(item.action) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(58.dp).clip(CircleShape).background(Color(0xFFF0F0ED)), contentAlignment = Alignment.Center) {
                    Icon(item.icon, null, tint = Color(0xFF111111), modifier = Modifier.size(27.dp))
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(item.subtitle, fontSize = 14.sp, color = Color(0xFF858581), lineHeight = 19.sp)
                }
                Icon(Icons.Default.ChevronRight, null, tint = Color.LightGray)
            }
            if (index != rows.lastIndex) HorizontalDivider(color = Color(0xFFF0F0EE), modifier = Modifier.padding(start = 74.dp))
        }
    }
}

@Composable
private fun RecycleBinPage(rootUri: Uri?, refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val trashDir = remember { File(context.filesDir, "recycle_bin").apply { mkdirs() } }
    var files by remember(refresh) { mutableStateOf(trashDir.listFiles()?.toList().orEmpty()) }
    var message by remember { mutableStateOf<String?>(null) }
    Text("Files moved to this app's recycle bin are stored privately on this device.", color = Color.Gray, fontSize = 13.sp)
    if (files.isEmpty()) Text("Recycle bin is empty.", color = Color.Gray, modifier = Modifier.padding(top = 18.dp))
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(files, key = { it.absolutePath }) { file ->
            Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DeleteOutline, null, tint = Color.Gray)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) { Text(file.name); Text(formatToolSize(file.length()), color = Color.Gray, fontSize = 12.sp) }
                TextButton(onClick = {
                    val dest = rootUri?.let { DocumentFile.fromTreeUri(context, it) }
                    val target = dest?.createFile("application/octet-stream", file.name)
                    if (target != null) {
                        file.inputStream().use { input -> context.contentResolver.openOutputStream(target.uri)?.use { input.copyTo(it) } }
                        file.delete()
                        files = trashDir.listFiles()?.toList().orEmpty()
                        message = "File restored to the selected folder."
                        onChanged()
                    } else message = "Choose a writable folder before restoring."
                }) { Text("Restore") }
                IconButton(onClick = { file.delete(); files = trashDir.listFiles()?.toList().orEmpty(); onChanged() }) { Icon(Icons.Default.DeleteForever, "Delete permanently") }
            }
        }
    }
    if (message != null) Text(message!!, color = Color(0xFF267A45))
}

@Composable
private fun InstalledAppsPage() {
    val context = LocalContext.current
    val apps = remember {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        context.packageManager.queryIntentActivities(intent, 0)
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(context.packageManager).toString().lowercase() }
    }
    Text("Launchable apps installed on this device. Android may limit which apps are visible.", color = Color.Gray, fontSize = 13.sp)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(apps, key = { it.activityInfo.packageName }) { info ->
            Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(14.dp)).clickable {
                val launch = context.packageManager.getLaunchIntentForPackage(info.activityInfo.packageName)
                if (launch != null) context.startActivity(launch)
            }.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Android, null, tint = Color(0xFF4385F5), modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(info.loadLabel(context.packageManager).toString(), fontWeight = FontWeight.Medium)
                    Text(info.activityInfo.packageName, color = Color.Gray, fontSize = 11.sp)
                }
                IconButton(onClick = {
                    try {
                        val apk = File(info.activityInfo.applicationInfo.sourceDir)
                        val apkUri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/vnd.android.package-archive"
                            putExtra(Intent.EXTRA_STREAM, apkUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share APK"))
                    } catch (_: Exception) { }
                }) { Icon(Icons.Default.Share, "Share APK", tint = Color.Gray) }
            }
        }
    }
}

private fun sha256(context: Context, uri: Uri): String? {
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n <= 0) break; digest.update(buffer, 0, n) }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { null }
}

private fun displayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

private fun openDocument(context: Context, uri: Uri, mime: String?) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (_: Exception) { }
}

private fun formatToolSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
