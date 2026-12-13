package app.telefy.cloud

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File

data class TelegramAuthUiState(
    val stage: Stage = Stage.IDLE,
    val message: String = "",
    val displayName: String = "",
    val cloudFiles: List<TelegramCloudFile> = emptyList(),
    val cloudLoading: Boolean = false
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
    @Volatile private var latestCloudFiles: List<TelegramCloudFile> = emptyList()

    private fun publish(state: TelegramAuthUiState) {
        mainHandler.post { onStateChanged(state) }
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
            if (update is TdApi.UpdateAuthorizationState) {
                handleAuthorizationState(update.authorizationState, apiId, apiHash)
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
                        openSavedMessages(result.id)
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
