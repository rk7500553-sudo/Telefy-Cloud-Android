package app.telefy.cloud

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class TelegramCloudFolder(val chatId: Long, val title: String, val kind: String = "Private folder")

data class TelegramAuthUiState(
    val stage: Stage = Stage.IDLE,
    val message: String = "",
    val displayName: String = "",
    val cloudFiles: List<TelegramCloudFile> = emptyList(),
    val cloudLoading: Boolean = false,
    val canLoadMore: Boolean = false,
    val folders: List<TelegramCloudFolder> = emptyList(),
    val activeFolderId: Long? = null
) {
    enum class Stage {
        IDLE, CONNECTING, SENDING_CODE, WAITING_FOR_CODE, CHECKING_CODE,
        WAITING_FOR_PASSWORD, CHECKING_PASSWORD, AUTHORIZED, ERROR
    }
}

data class TelegramCloudFile(
    val messageId: Long,
    val fileId: Int,
    val name: String,
    val mimeType: String,
    val size: Long,
    val downloadedPath: String = "",
    val progress: Int = 0
)

/**
 * Real Telegram user authentication backed by Telegram's official TDLib Java/JNI client.
 * Never logs phone numbers, API hashes, login codes, or 2FA passwords.
 */
class TelegramClientManager(
    context: Context,
    private val credentialsStore: TelegramApiCredentialsStore,
    private val onStateChanged: (TelegramAuthUiState) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var client: Client? = null
    @Volatile private var pendingPhoneNumber: String = ""
    @Volatile private var phoneRequestSent = false
    @Volatile private var savedMessagesChatId: Long = 0L
    @Volatile private var currentUserId: Long = 0L
    @Volatile private var activeCloudChatId: Long = 0L
    @Volatile private var activeFolderId: Long? = null
    @Volatile private var knownFolders: List<TelegramCloudFolder> = emptyList()
    private val folderPrefs = appContext.getSharedPreferences("telegram_cloud_folders", Context.MODE_PRIVATE)
    @Volatile private var latestCloudFiles: List<TelegramCloudFile> = emptyList()
    // Source files must remain intact until TDLib reports that the remote upload is complete.
    private val pendingUploadSources = ConcurrentHashMap.newKeySet<String>()

    init { knownFolders = loadStoredFolders() }

    private fun loadStoredFolders(): List<TelegramCloudFolder> {
        val raw = folderPrefs.getString("folders", "[]") ?: "[]"
        return try {
            val array = org.json.JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optLong("chatId", 0L)
                val title = item.optString("title", "").trim()
                if (id == 0L || title.isBlank()) null else TelegramCloudFolder(id, title, item.optString("kind", "Private folder"))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun persistFolders() {
        val array = org.json.JSONArray()
        knownFolders.forEach { folder ->
            array.put(org.json.JSONObject().put("chatId", folder.chatId).put("title", folder.title).put("kind", folder.kind))
        }
        folderPrefs.edit().putString("folders", array.toString()).apply()
    }
    @Volatile private var oldestLoadedMessageId: Long = 0L
    @Volatile private var canLoadMoreSavedMessages: Boolean = false

    private fun publish(state: TelegramAuthUiState) {
        val enriched = state.copy(folders = knownFolders, activeFolderId = activeFolderId)
        mainHandler.post { onStateChanged(enriched) }
    }

    private fun requestPhoneNumberIfNeeded() {
        if (pendingPhoneNumber.isBlank() || phoneRequestSent) return
        phoneRequestSent = true
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.SENDING_CODE, "Requesting Telegram login code…"))
        client?.send(TdApi.SetAuthenticationPhoneNumber(pendingPhoneNumber, null)) { result ->
            if (result is TdApi.Error) {
                phoneRequestSent = false
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Could not send login code: ${result.message}"))
            }
        }
    }

    fun initialize(apiIdText: String, apiHash: String) {
        val apiId = apiIdText.toIntOrNull() ?: return
        if (apiId <= 0 || !apiHash.matches(Regex("^[a-fA-F0-9]{32}$")) || client != null) return
        client = createTelegramClient(apiId, apiHash)
    }

    fun startLogin(apiIdText: String, apiHash: String, phoneNumber: String) {
        val apiId = apiIdText.toIntOrNull()
        if (apiId == null || apiId <= 0) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Enter a valid Telegram API ID."))
            return
        }
        if (!apiHash.matches(Regex("^[a-fA-F0-9]{32}$"))) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Enter a valid 32-character API Hash."))
            return
        }
        if (!phoneNumber.matches(Regex("^\\+[1-9][0-9]{6,14}$"))) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Enter your phone number with country code, e.g. +8801XXXXXXXXX."))
            return
        }
        pendingPhoneNumber = phoneNumber
        phoneRequestSent = false
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.CONNECTING, "Connecting securely to Telegram…"))
        try {
            if (client == null) client = createTelegramClient(apiId, apiHash)
            else requestPhoneNumberIfNeeded()
        } catch (error: Throwable) {
            client = null
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, safeError(error)))
        }
    }

    private fun createTelegramClient(apiId: Int, apiHash: String): Client {
        return Client.create({ update ->
            when (update) {
                is TdApi.UpdateAuthorizationState -> handleAuthorizationState(update.authorizationState, apiId, apiHash)
                is TdApi.UpdateFile -> updateCloudFile(update.file)
            }
        }, null, null)
    }

    private fun handleAuthorizationState(
        state: TdApi.AuthorizationState,
        apiId: Int,
        apiHash: String
    ) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val databaseDir = File(appContext.filesDir, "telegram/tdlib").apply { mkdirs() }
                val filesDir = File(appContext.filesDir, "telegram/files").apply { mkdirs() }
                val parameters = TdApi.SetTdlibParameters()
                parameters.databaseDirectory = databaseDir.absolutePath
                parameters.filesDirectory = filesDir.absolutePath
                parameters.databaseEncryptionKey = credentialsStore.databaseEncryptionKey()
                parameters.useFileDatabase = true
                parameters.useChatInfoDatabase = true
                parameters.useMessageDatabase = true
                parameters.useSecretChats = false
                parameters.apiId = apiId
                parameters.apiHash = apiHash
                parameters.systemLanguageCode = appContext.resources.configuration.locales[0].toLanguageTag().ifBlank { "en" }
                parameters.deviceModel = Build.MODEL ?: "Android"
                parameters.systemVersion = Build.VERSION.RELEASE ?: "Android"
                parameters.applicationVersion = "0.1.0"
                client?.send(parameters) { result ->
                    if (result is TdApi.Error) {
                        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Telegram setup failed: ${result.message}"))
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                if (pendingPhoneNumber.isNotBlank()) requestPhoneNumberIfNeeded()
                else publish(TelegramAuthUiState(TelegramAuthUiState.Stage.IDLE, "Enter your phone number to connect Telegram."))
            }
            is TdApi.AuthorizationStateWaitCode -> {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.WAITING_FOR_CODE, "Enter the login code sent by Telegram."))
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD, "Your Telegram account has Two-Step Verification enabled. Enter its password."))
            }
            is TdApi.AuthorizationStateReady -> {
                client?.send(TdApi.GetMe()) { result ->
                    if (result is TdApi.User) {
                        val name = listOf(result.firstName, result.lastName).filter { it.isNotBlank() }.joinToString(" ")
                        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Telegram account connected successfully.", name))
                        currentUserId = result.id
                        openSavedMessages(result.id)
                        refreshAccountGroupsAndChannels(result.id)
                    } else {
                        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Telegram account connected successfully."))
                    }
                }
            }
            is TdApi.AuthorizationStateWaitEmailAddress ->
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Telegram requires email verification. This login step is not available in this app version yet."))
            is TdApi.AuthorizationStateWaitEmailCode ->
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Telegram requires an email verification code. This login step is not available in this app version yet."))
            is TdApi.AuthorizationStateWaitRegistration ->
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "This phone number is not registered. Account registration is not available in this app version yet."))
            is TdApi.AuthorizationStateWaitPremiumPurchase ->
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Telegram requires Premium for this login method."))
            is TdApi.AuthorizationStateClosed -> {
                client = null
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.IDLE, "Telegram session closed."))
            }
            else -> Unit
        }
    }

    /**
     * Finds groups and channels created by the signed-in account.
     * Main and archived chat lists are both scanned; only chats where
     * Telegram reports the current user as the creator are shown.
     */
    fun refreshAccountGroupsAndChannels(userId: Long = currentUserId) {
        val activeClient = client ?: return
        if (userId == 0L) return
        val chatIds = ConcurrentHashMap.newKeySet<Long>()
        val listsFinished = java.util.concurrent.atomic.AtomicInteger(0)

        fun finishScan() {
            val ids = chatIds.toList()
            if (ids.isEmpty()) {
                val privateFolders = knownFolders.filter { it.kind == "Private folder" }
                knownFolders = privateFolders
                persistFolders()
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Telegram groups and channels synced.", cloudFiles = latestCloudFiles))
                return
            }
            val remaining = java.util.concurrent.atomic.AtomicInteger(ids.size)
            val found = java.util.Collections.synchronizedList(mutableListOf<TelegramCloudFolder>())
            fun completed() {
                if (remaining.decrementAndGet() == 0) {
                    val privateFolders = knownFolders.filter { it.kind == "Private folder" }
                    knownFolders = (privateFolders + found.toList())
                        .distinctBy { it.chatId }
                        .sortedBy { it.title.lowercase() }
                    persistFolders()
                    publish(TelegramAuthUiState(
                        TelegramAuthUiState.Stage.AUTHORIZED,
                        "Synced ${found.size} groups/channels created by your account.",
                        cloudFiles = latestCloudFiles
                    ))
                }
            }
            ids.forEach { chatId ->
                activeClient.send(TdApi.GetChat(chatId)) { chatResult ->
                    val chat = chatResult as? TdApi.Chat
                    val kind = when (val type = chat?.type) {
                        is TdApi.ChatTypeBasicGroup -> "Group"
                        is TdApi.ChatTypeSupergroup -> if (type.isChannel) "Channel" else "Group"
                        else -> null
                    }
                    if (chat == null || kind == null) {
                        completed()
                    } else {
                        activeClient.send(TdApi.GetChatMember(chatId, TdApi.MessageSenderUser(userId))) { memberResult ->
                            val member = memberResult as? TdApi.ChatMember
                            if (member?.status is TdApi.ChatMemberStatusCreator) {
                                found.add(TelegramCloudFolder(chat.id, chat.title, kind))
                            }
                            completed()
                        }
                    }
                }
            }
        }

        fun loadChatList(chatList: TdApi.ChatList) {
            activeClient.send(TdApi.GetChats(chatList, 1000)) { result ->
                if (result is TdApi.Chats) result.chatIds.forEach { chatIds.add(it) }
                if (listsFinished.incrementAndGet() == 2) finishScan()
            }
        }
        publish(TelegramAuthUiState(
            TelegramAuthUiState.Stage.AUTHORIZED,
            "Syncing your Telegram groups and channels…",
            cloudFiles = latestCloudFiles,
            cloudLoading = true
        ))
        loadChatList(TdApi.ChatListMain())
        loadChatList(TdApi.ChatListArchive())
    }

    fun refreshSavedMessages() {
        refreshAccountGroupsAndChannels()
        val chatId = activeCloudChatId.takeIf { it != 0L } ?: savedMessagesChatId
        if (chatId != 0L) {
            loadSavedMessages(chatId)
        } else {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Reconnecting to Saved Messages…", cloudLoading = true))
            client?.send(TdApi.GetMe()) { result ->
                if (result is TdApi.User) openSavedMessages(result.id)
                else if (result is TdApi.Error) publish(
                    TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Could not identify your Telegram account: ${result.message}")
                )
            }
        }
    }

    private fun openSavedMessages(userId: Long) {
        activeFolderId = null
        // Ensure TDLib has a chat object for the account's self-chat (Saved Messages).
        client?.send(TdApi.CreatePrivateChat(userId, true)) { result ->
            if (result is TdApi.Chat) {
                savedMessagesChatId = result.id
                loadSavedMessages(result.id)
            } else if (result is TdApi.Error) {
                // Fall back to the already-known self chat on older TDLib databases.
                client?.send(TdApi.GetChat(userId)) { fallback ->
                    if (fallback is TdApi.Chat) {
                        savedMessagesChatId = fallback.id
                        loadSavedMessages(fallback.id)
                    } else {
                        val reason = if (fallback is TdApi.Error) fallback.message else result.message
                        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Connected, but Saved Messages could not be opened: $reason"))
                    }
                }
            }
        }
    }

    private fun loadSavedMessages(chatId: Long) {
        activeCloudChatId = chatId
        oldestLoadedMessageId = 0L
        canLoadMoreSavedMessages = false
        requestSavedMessagesPage(chatId, loadOlder = false)
    }

    fun loadMoreSavedMessages() {
        val chatId = activeCloudChatId.takeIf { it != 0L } ?: savedMessagesChatId
        if (chatId == 0L || !canLoadMoreSavedMessages || oldestLoadedMessageId == 0L) return
        requestSavedMessagesPage(chatId, loadOlder = true)
    }

    private fun requestSavedMessagesPage(chatId: Long, loadOlder: Boolean) {
        val activeClient = client
        if (activeClient == null) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Telegram is not connected. Reconnect and try again.", cloudFiles = latestCloudFiles))
            return
        }
        val offsetMessageId = if (loadOlder) oldestLoadedMessageId else 0L
        publish(TelegramAuthUiState(
            TelegramAuthUiState.Stage.AUTHORIZED,
            if (loadOlder) "Loading older files…" else "Loading Saved Messages…",
            cloudFiles = latestCloudFiles,
            cloudLoading = true,
            canLoadMore = canLoadMoreSavedMessages
        ))
        activeClient.send(TdApi.GetChatHistory(chatId, offsetMessageId, 0, 100, false)) { result ->
            if (result is TdApi.Messages) {
                val page = result.messages
                val oldestInPage = page.minOfOrNull { it.id } ?: 0L
                if (oldestInPage > 0L) {
                    oldestLoadedMessageId = if (oldestLoadedMessageId == 0L) oldestInPage else minOf(oldestLoadedMessageId, oldestInPage)
                }
                canLoadMoreSavedMessages = page.size >= 100 && oldestInPage > 0L
                val pageFiles = page.mapNotNull { toCloudFile(it) }
                latestCloudFiles = (if (loadOlder) latestCloudFiles + pageFiles else pageFiles)
                    .distinctBy { it.messageId }
                    .sortedByDescending { it.messageId }
                val status = when {
                    latestCloudFiles.isEmpty() && canLoadMoreSavedMessages -> "No supported files on this page. Load older messages to continue."
                    latestCloudFiles.isEmpty() -> "Saved Messages opened. No supported files were found."
                    loadOlder -> "Loaded older messages. Showing ${latestCloudFiles.size} files."
                    else -> "Loaded ${latestCloudFiles.size} files from Saved Messages."
                }
                publish(TelegramAuthUiState(
                    TelegramAuthUiState.Stage.AUTHORIZED,
                    status,
                    cloudFiles = latestCloudFiles,
                    canLoadMore = canLoadMoreSavedMessages
                ))
            } else if (result is TdApi.Error) {
                publish(TelegramAuthUiState(
                    TelegramAuthUiState.Stage.AUTHORIZED,
                    "Could not load Saved Messages: ${result.message}",
                    cloudFiles = latestCloudFiles,
                    canLoadMore = canLoadMoreSavedMessages
                ))
            }
        }
    }

    private fun toCloudFile(message: TdApi.Message): TelegramCloudFile? {
        val content = message.content
        val file: TdApi.File
        val name: String
        val mime: String
        when (content) {
            is TdApi.MessageDocument -> {
                file = content.document.document
                name = content.document.fileName.ifBlank { "Document ${message.id}" }
                mime = content.document.mimeType.ifBlank { "application/octet-stream" }
            }
            is TdApi.MessageVideo -> {
                file = content.video.video
                name = content.video.fileName.ifBlank { "Video ${message.id}.mp4" }
                mime = content.video.mimeType.ifBlank { "video/mp4" }
            }
            is TdApi.MessageAudio -> {
                file = content.audio.audio
                name = content.audio.fileName.ifBlank { "Audio ${message.id}" }
                mime = content.audio.mimeType.ifBlank { "audio/mpeg" }
            }
            is TdApi.MessageAnimation -> {
                file = content.animation.animation
                name = content.animation.fileName.ifBlank { "Animation ${message.id}.mp4" }
                mime = content.animation.mimeType.ifBlank { "video/mp4" }
            }
            is TdApi.MessagePhoto -> {
                val largest = content.photo.sizes.maxByOrNull { it.photo.size } ?: return null
                file = largest.photo
                name = "Photo_${message.id}.jpg"
                mime = "image/jpeg"
            }
            is TdApi.MessageVoiceNote -> {
                file = content.voiceNote.voice
                name = "Voice_${message.id}.ogg"
                mime = "audio/ogg"
            }
            else -> return null
        }
        val progress = if (file.local.isDownloadingCompleted) 100 else
            (file.local.downloadedSize.toDouble() / file.size.coerceAtLeast(1L) * 100).toInt().coerceIn(0, 99)
        return TelegramCloudFile(message.id, file.id, name, mime, file.size, file.local.path, progress)
    }

    private fun updateCloudFile(file: TdApi.File) {
        val list = latestCloudFiles.toMutableList()
        val index = list.indexOfFirst { it.fileId == file.id }
        if (index < 0) return
        val item = list[index]
        val progress = if (file.local.isDownloadingCompleted) 100 else
            (file.local.downloadedSize.toDouble() / file.size.coerceAtLeast(1L) * 100).toInt().coerceIn(0, 99)
        list[index] = item.copy(downloadedPath = if (progress == 100) file.local.path else item.downloadedPath, progress = progress)
        latestCloudFiles = list

        // Upload completion is separate from SendMessage's initial acknowledgement.
        // Never delete the local source while TDLib is still reading/uploading it.
        if (file.remote.isUploadingCompleted) {
            val sourcePath = file.local.path
            if (sourcePath.isNotBlank() && pendingUploadSources.remove(sourcePath)) {
                File(sourcePath).delete()
                File(sourcePath).parentFile?.delete()
            }
        }
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "File status updated.", cloudFiles = list))
    }

    fun createFolder(titleInput: String) {
        val title = titleInput.trim().take(80)
        if (title.isBlank()) { publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Enter a folder name.")); return }
        val activeClient = client
        if (activeClient == null) { publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Connect Telegram before creating a folder.")); return }
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Creating private Telegram group…", cloudFiles = latestCloudFiles, cloudLoading = true))
        activeClient.send(TdApi.CreateNewSupergroupChat(title, false, false, "Private file storage created by Telefy Cloud", null, 0, false)) { result ->
            if (result is TdApi.Chat) {
                val folder = TelegramCloudFolder(result.id, title, "Private folder")
                knownFolders = (knownFolders.filterNot { it.chatId == result.id } + folder).sortedBy { it.title.lowercase() }
                persistFolders(); activeFolderId = result.id; latestCloudFiles = emptyList(); loadSavedMessages(result.id)
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Private folder created in your Telegram account.", cloudFiles = emptyList()))
            } else if (result is TdApi.Error) {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Could not create Telegram group: " + result.message, cloudFiles = latestCloudFiles))
            }
        }
    }

    fun openFolder(chatId: Long) {
        val folder = knownFolders.firstOrNull { it.chatId == chatId } ?: return
        activeFolderId = folder.chatId; latestCloudFiles = emptyList(); loadSavedMessages(folder.chatId)
    }

    fun openSavedMessagesFolder() {
        activeFolderId = null; latestCloudFiles = emptyList()
        val chatId = savedMessagesChatId
        if (chatId != 0L) loadSavedMessages(chatId)
    }

    fun downloadCloudFile(fileId: Int) {
        client?.send(TdApi.DownloadFile(fileId, 32, 0L, 0L, false)) { result ->
            if (result is TdApi.Error) publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Download failed: ${result.message}", cloudFiles = latestCloudFiles))
        }
    }

    fun uploadFile(localPath: String, fileName: String) = uploadFiles(listOf(localPath to fileName))

    /**
     * Uploads a batch in order so multiple large files do not overwhelm the
     * Telegram client or the device. Each temporary source file is removed
     * after TDLib has finished processing that upload.
     */
    fun uploadFiles(files: List<Pair<String, String>>) {
        if (files.isEmpty()) return
        val chatId = activeCloudChatId.takeIf { it != 0L } ?: savedMessagesChatId
        val telegramClient = client
        if (chatId == 0L || telegramClient == null) {
            files.forEach { File(it.first).delete() }
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Telegram is not ready. Please reconnect and try again.", cloudFiles = latestCloudFiles))
            return
        }

        var uploaded = 0
        var failed = 0
        var nextIndex = 0
        lateinit var sendNext: () -> Unit
        sendNext = {
            if (nextIndex >= files.size) {
                loadSavedMessages(chatId)
                val summary = if (failed == 0) {
                    "Uploaded $uploaded of ${files.size} files."
                } else {
                    "Uploaded $uploaded of ${files.size}; $failed failed. Please retry the failed files."
                }
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, summary, cloudFiles = latestCloudFiles))
            } else {
                val current = files[nextIndex]
                val itemNumber = nextIndex + 1
                nextIndex++
                val (localPath, fileName) = current
                val source = File(localPath)
                if (!source.isFile || source.length() <= 0L) {
                    failed++
                    source.delete()
                    source.parentFile?.delete()
                    sendNext()
                } else {
                    publish(TelegramAuthUiState(
                        TelegramAuthUiState.Stage.AUTHORIZED,
                        "Uploading original file $itemNumber of ${files.size}: $fileName",
                        cloudFiles = latestCloudFiles
                    ))
                    // Always send as a Telegram document: no photo/video transcoding or resizing.
                    val document = TdApi.InputDocument(TdApi.InputFileLocal(localPath), null, false)
                    val input = TdApi.InputMessageDocument(document, TdApi.FormattedText(fileName, emptyArray()))
                    pendingUploadSources.add(source.absolutePath)
                    telegramClient.send(TdApi.SendMessage(chatId, null, null, null, null, input)) { result ->
                        if (result is TdApi.Error) {
                            failed++
                            pendingUploadSources.remove(source.absolutePath)
                            source.delete()
                            source.parentFile?.delete()
                        } else {
                            uploaded++
                        }
                        sendNext()
                    }
                }
            }
        }
        sendNext()
    }

    fun deleteCloudFile(messageId: Long) {
        val chatId = activeCloudChatId.takeIf { it != 0L } ?: savedMessagesChatId
        if (chatId == 0L) return
        client?.send(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true)) { result ->
            if (result is TdApi.Error) publish(TelegramAuthUiState(TelegramAuthUiState.Stage.AUTHORIZED, "Delete failed: ${result.message}", cloudFiles = latestCloudFiles))
            else loadSavedMessages(chatId)
        }
    }

    fun submitCode(code: String) {
        if (code.isBlank()) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Enter the Telegram login code."))
            return
        }
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.CHECKING_CODE, "Verifying login code…"))
        client?.send(TdApi.CheckAuthenticationCode(code.trim())) { result ->
            if (result is TdApi.Error) {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.WAITING_FOR_CODE, "Code verification failed: ${result.message}"))
            }
        }
    }

    fun submitPassword(password: String) {
        if (password.isBlank()) {
            publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Enter your Two-Step Verification password."))
            return
        }
        publish(TelegramAuthUiState(TelegramAuthUiState.Stage.CHECKING_PASSWORD, "Verifying Two-Step Verification…"))
        client?.send(TdApi.CheckAuthenticationPassword(password)) { result ->
            if (result is TdApi.Error) {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.WAITING_FOR_PASSWORD, "Password verification failed: ${result.message}"))
            }
        }
    }

    fun close() {
        val active = client ?: return
        active.send(TdApi.Close()) { }
    }

    fun logout() {
        client?.send(TdApi.LogOut()) { result ->
            if (result is TdApi.Error) {
                publish(TelegramAuthUiState(TelegramAuthUiState.Stage.ERROR, "Could not log out: ${result.message}"))
            }
        }
    }

    private fun safeError(error: Throwable): String =
        error.message?.take(180) ?: "Telegram client could not start. Check the app build and try again."
}
