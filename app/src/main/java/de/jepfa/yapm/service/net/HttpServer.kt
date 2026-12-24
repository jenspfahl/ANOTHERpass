package de.jepfa.yapm.service.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.text.format.Formatter
import android.util.Base64
import androidx.appcompat.app.AppCompatActivity
import de.jepfa.yapm.R
import de.jepfa.yapm.model.Validable.Companion.FAILED_STRING
import de.jepfa.yapm.model.encrypted.CipherAlgorithm
import de.jepfa.yapm.model.encrypted.EncWebExtension
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.encrypted.EncryptedType
import de.jepfa.yapm.model.secret.Key
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.io.TempFileService
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.ui.importcredentials.ImportCredentialsActivity
import de.jepfa.yapm.ui.importvault.ImportVaultActivity
import de.jepfa.yapm.util.*
import io.ktor.http.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.math.BigInteger
import java.net.InetAddress
import java.util.*



object HttpServer {

    const val NO_IP_ADDRESS_AVAILABLE = "0.0.0.0"
    const val DEFAULT_HTTP_SERVER_PORT = 8787
    const val MAX_UPLOAD_PAYLOAD_CHARS = FileUtil.MAX_FILE_SIZE_MB * 2
    val SERVER_LOG_PREFIX = Constants.LOG_PREFIX + "HttpServer"

    private val REGEX_WEB_CLIENT_ID = Regex("[A-Z]{3}-[A-Z]{3}")
    private val pendingDownloadStore = PendingFileTransferStore()
    private val pendingUploadStore = PendingFileTransferStore()

    enum class Action {LINKING, REQUEST_CREDENTIAL}

    interface HttpServerCallback {
        fun handleOnWifiEstablished()
        fun handleOnWifiUnavailable()
        fun handleOnIncomingRequest(webClientId: String?)
    }

    interface HttpCallback {
        fun handleHttpRequest(
            action: Action,
            webClientId: String,
            webExtension: EncWebExtension,
            message: JSONObject,
            origin: RequestConnectionPoint
        ): Pair<HttpStatusCode, JSONObject>
    }


    private val serverMutex = Mutex()
    private val requestThrottle = RequestFailureThrottle()
    private var appContext: Context? = null
    private var currentNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var currentActivity: WeakReference<SecureActivity>? = null
    @Volatile
    private var serverStatusCallback: HttpServerCallback? = null

    private var httpServer: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null
    @Volatile
    private var isHttpServerRunning = false
    @Volatile
    private var isHttpServerStarting = false
    @Volatile
    private var isHttpServerStopping = false

    var linkHttpCallback: HttpCallback? = null
    var requestCredentialHttpCallback: HttpCallback? = null

    fun attachUiCallbacks(activity: SecureActivity, httpServerCallback: HttpServerCallback) {
        appContext = activity.applicationContext
        currentActivity = WeakReference(activity)
        serverStatusCallback = httpServerCallback
    }

    fun detachUiCallbacks(activity: SecureActivity) {
        if (currentActivity?.get() === activity) {
            currentActivity = null
            serverStatusCallback = null
        }
        if (requestCredentialHttpCallback === activity) {
            requestCredentialHttpCallback = null
        }
    }

    private suspend fun startApiServerInternal(_port: Int): Boolean {
        isHttpServerStarting = true

        Logger.i("HTTP", "start API server")
        try {

            Logger.i("HTTP", "launch API server")
            if (httpServer != null) {
                httpServer?.stopSuspend(gracePeriodMillis = 100, timeoutMillis = 500)
                httpServer = null
            }

            httpServer = embeddedServer(Netty, port = _port) {
                routing {
                    options {
                        call.response.header(
                            "Access-Control-Allow-Origin",
                            "*"
                        )
                        call.response.header(
                            "Access-Control-Allow-Headers",
                            "X-WebClientId,Content-Type"
                        )

                        call.respond(
                            status = HttpStatusCode.OK,
                            message = ""
                        )
                    }
                    options("/{uploadKey}") {
                        call.response.header(
                            "Access-Control-Allow-Origin",
                            "*"
                        )
                        call.response.header(
                            "Access-Control-Allow-Headers",
                            "X-WebClientId,Content-Type"
                        )
                        call.response.header(
                            "Access-Control-Allow-Methods",
                            "GET,POST,OPTIONS"
                        )

                        call.respond(
                            status = HttpStatusCode.OK,
                            message = ""
                        )
                    }
                    get("/") {

                        serverLog(
                            origin = call.request.origin,
                            msg = "GET request received, ignored",
                        )

                        call.respondText(
                            text = "Download the ANOTHERpass browser extension to use the app as a credential server. It can be downloaded <a href=\"https://anotherpass.jepfa.de/extension/\">here</a>.",
                            contentType = ContentType("text", "html"),
                        )

                    }
                    get("/{downloadKey}") {

                        call.response.header(
                            "Access-Control-Allow-Origin",
                            "*"
                        )

                        if (Session.isDenied()) {
                            respondError(
                                null,
                                HttpStatusCode.Unauthorized,
                                "no active session",
                            )
                            shutdownAllAsync()
                            return@get
                        }

                        if (respondIfThrottled(null)) {
                            return@get
                        }

                        val lockCheckContext = currentActivity?.get() ?: appContext
                        if (lockCheckContext != null && SecretService.isDeviceLocked(lockCheckContext)) {
                            respondError(
                                null,
                                HttpStatusCode.Unauthorized,
                                "device locked",
                            )
                            return@get
                        }

                        val downloadKey = call.parameters["downloadKey"]

                        if (!downloadKey.isNullOrEmpty()) {

                            Logger.i("HTTP", "download request for $downloadKey")

                            val pending = pendingDownloadStore.consume(downloadKey)
                            if (pending == null) {
                                respondError(
                                    null,
                                    HttpStatusCode.NotFound,
                                    "Unknown file to download"
                                )
                            }
                            else {

                                val webClientId = downloadKey.substringBefore("_")
                                val file = TempFileService.unholdVaultBackupFile()

                                Logger.i(
                                    "HTTP",
                                    "continuing download request for $webClientId and ${file?.name}"
                                )

                                if (file != null && file.exists()) {
                                    val secretKey = pending.secretKey
                                    if (secretKey != null) {
                                        val encContext = lockCheckContext ?: appContext
                                        if (encContext == null) {
                                            secretKey.clear()
                                            file.delete()
                                            respondError(
                                                webClientId,
                                                HttpStatusCode.InternalServerError,
                                                "Missing encryption context"
                                            )
                                            return@get
                                        }
                                        val aesHolder = SecretService.buildAesKey(secretKey, encContext)
                                        try {
                                            val plainText = file.readText(Charsets.UTF_8)
                                            val encrypted = SecretService.encryptCommonString(
                                                EncryptedType(EncryptedType.Types.ENC_WEB_MESSAGE),
                                                aesHolder,
                                                plainText
                                            )
                                            respondEncryptedFile(webClientId, file.name, encrypted.toBase64String())
                                        } finally {
                                            secretKey.clear()
                                            aesHolder.destroy()
                                            file.delete()
                                        }
                                    } else {
                                        respondFile(webClientId, file)
                                    }
                                } else {
                                    pending.secretKey?.clear()
                                    respondError(
                                        webClientId,
                                        HttpStatusCode.NotFound,
                                        "No file to download"
                                    )
                                }
                            }
                        }
                        else {
                            respondError(
                                null,
                                HttpStatusCode.BadRequest,
                                "Missing download key"
                            )
                        }
                    }
                    post("/{uploadKey}") {
                        call.response.header(
                            "Access-Control-Allow-Origin",
                            "*"
                        )

                        if (Session.isDenied()) {
                            respondError(
                                null,
                                HttpStatusCode.Unauthorized,
                                "no active session",
                            )
                            shutdownAllAsync()
                            return@post
                        }

                        if (respondIfThrottled(null)) {
                            return@post
                        }

                        val activeActivity = currentActivity?.get()
                        val lockCheckContext = activeActivity ?: appContext
                        if (lockCheckContext != null && SecretService.isDeviceLocked(lockCheckContext)) {
                            respondError(
                                null,
                                HttpStatusCode.Unauthorized,
                                "device locked",
                            )
                            return@post
                        }

                        if (activeActivity == null) {
                            respondError(
                                null,
                                HttpStatusCode.ServiceUnavailable,
                                "no active activity",
                            )
                            return@post
                        }

                        val uploadKey = call.parameters["uploadKey"]
                        if (uploadKey.isNullOrEmpty()) {
                            respondError(
                                null,
                                HttpStatusCode.BadRequest,
                                "Missing upload key",
                            )
                            return@post
                        }

                        val contentLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        if (contentLength != null && contentLength > MAX_UPLOAD_PAYLOAD_CHARS) {
                            respondError(
                                null,
                                HttpStatusCode.PayloadTooLarge,
                                "Upload payload too large",
                            )
                            return@post
                        }

                        val pending = pendingUploadStore.consume(uploadKey)
                        if (pending == null) {
                            respondError(
                                null,
                                HttpStatusCode.NotFound,
                                "Unknown upload key",
                            )
                            return@post
                        }

                        val webClientId = uploadKey.substringBefore("_")
                        val secretKey = pending.secretKey
                        if (secretKey == null) {
                            respondError(
                                webClientId,
                                HttpStatusCode.InternalServerError,
                                "Missing upload secret",
                            )
                            return@post
                        }

                        val aesHolder = SecretService.buildAesKey(secretKey, activeActivity)
                        try {
                            val body = call.receiveText()
                            if (body.length > MAX_UPLOAD_PAYLOAD_CHARS) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.PayloadTooLarge,
                                    "Upload payload too large",
                                )
                                return@post
                            }

                            val encrypted = Encrypted.fromEncryptedBase64StringWithCheck(body)
                            if (encrypted == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Malformed encrypted upload payload",
                                )
                                return@post
                            }

                            val decryptedJson = SecretService.decryptCommonString(aesHolder, encrypted)
                            if (decryptedJson == FAILED_STRING) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Cannot decrypt uploaded file",
                                )
                                return@post
                            }

                            val uploadObj = JSONObject(decryptedJson)
                            val rawFilename = uploadObj.optString("filename")
                            if (!TempFileService.isSupportedImportFileName(rawFilename)) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Unsupported import file type",
                                )
                                return@post
                            }
                            val sanitizedFilename = TempFileService.sanitizeImportFileName(rawFilename)
                            val dataBase64 = uploadObj.optString("dataBase64")
                            val fileBytes = Base64.decode(dataBase64, Base64.DEFAULT)
                            if (fileBytes.isEmpty() || fileBytes.size > FileUtil.MAX_FILE_SIZE_MB) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Invalid import file size",
                                )
                                return@post
                            }

                            val tempFile = TempFileService.createImportTempFile(
                                activeActivity,
                                sanitizedFilename,
                                fileBytes,
                            )

                            val okResponse = JSONObject().put("status", "ok")
                            respond(webClientId, okResponse.toString(), Pair(HttpStatusCode.OK, okResponse))

                            CoroutineScope(Dispatchers.Main).launch {
                                toastText(
                                    activeActivity,
                                    activeActivity.getString(R.string.import_credentials_file_received),
                                )
                                val importIntent = if (TempFileService.isVaultBackupFileName(sanitizedFilename)) {
                                    Intent(activeActivity, ImportVaultActivity::class.java).apply {
                                        putExtra(ImportVaultActivity.EXTRA_MODE, ImportVaultActivity.EXTRA_MODE_OVERRIDE_IMPORT)
                                        putExtra(ImportVaultActivity.EXTRA_IMPORT_FILE_PATH, tempFile.absolutePath)
                                        putExtra(ImportVaultActivity.EXTRA_IMPORT_FILE_NAME, sanitizedFilename)
                                    }
                                } else {
                                    Intent(activeActivity, ImportCredentialsActivity::class.java).apply {
                                        putExtra(ImportCredentialsActivity.EXTRA_IMPORT_FILE_PATH, tempFile.absolutePath)
                                        putExtra(ImportCredentialsActivity.EXTRA_IMPORT_FILE_NAME, sanitizedFilename)
                                    }
                                }
                                activeActivity.startActivity(importIntent)
                            }
                        } catch (e: Exception) {
                            DebugInfo.logException("HTTP", "Upload failed", e)
                            respondError(
                                webClientId,
                                HttpStatusCode.BadRequest,
                                "Invalid upload payload",
                            )
                        } finally {
                            secretKey.clear()
                            aesHolder.destroy()
                        }
                    }
                    post("/") {
                        var webClientId: String? = null
                        try {
                            call.response.header(
                                "Access-Control-Allow-Origin",
                                "*"
                            )

                            webClientId = call.request.headers["X-WebClientId"]

                            serverLog(
                                webClientId = webClientId,
                                origin = call.request.origin,
                                msg = "POST request received",
                            )

                            if (Session.isDenied()) {
                                respondError(
                                    null,
                                    HttpStatusCode.Unauthorized,
                                    "no active session",
                                )
                                shutdownAllAsync()
                                return@post
                            }

                            if (respondIfThrottled(webClientId)) {
                                return@post
                            }

                            val activeActivity = currentActivity?.get()
                            val lockCheckContext = activeActivity ?: appContext
                            if (lockCheckContext != null && SecretService.isDeviceLocked(lockCheckContext)) {
                                respondError(
                                    null,
                                    HttpStatusCode.Unauthorized,
                                    "device locked",
                                )
                                return@post
                            }

                            if (activeActivity == null) {
                                respondError(
                                    null,
                                    HttpStatusCode.ServiceUnavailable,
                                    "no active activity",
                                )
                                return@post
                            }

                            serverStatusCallback?.handleOnIncomingRequest(webClientId)

                            if (webClientId == null) {
                                //fail
                                respondError(
                                    null,
                                    HttpStatusCode.BadRequest,
                                    "X-WebClientId header missing",
                                )
                                return@post
                            }
                            if (!checkWebClientIdFormat(webClientId)) {
                                //fail
                                respondError(
                                    null,
                                    HttpStatusCode.BadRequest,
                                    "X-WebClientId malformed",
                                )
                                return@post
                            }

                            val masterKey = activeActivity.masterSecretKey
                            if (masterKey == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.Unauthorized,
                                    "Locked",
                                )
                                return@post
                            }

                            val webExtension =
                                activeActivity.getApp().webExtensionRepository.getAllSync()
                                    .find {
                                        SecretService.decryptCommonString(
                                            masterKey,
                                            it.webClientId
                                        ) == webClientId
                                    }
                            if (webExtension == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.NotFound,
                                    "webClientId is unknown",
                                )
                                return@post
                            }
                            Logger.d("HTTP", "checking WebExtensionId: ${webExtension.id}")

                            if (!webExtension.enabled) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.Forbidden,
                                    "webClientId is blocked",
                                )
                                return@post
                            }
                            Logger.d("HTTP", "handling WebExtensionId: ${webExtension.id}")

                            val body = call.receive<String>()

                            Logger.d("HTTP", "requesting web extension: $webClientId")

                            val sharedBaseOrLinkingSessionKey = SecretService.decryptKey(masterKey, webExtension.sharedBaseKey)
                            if (!sharedBaseOrLinkingSessionKey.isValid()) {
                                Logger.w("HTTP", "No configured base key")
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "No base key",
                                )
                                return@post
                            }

                            val payload = JSONObject(body)


                            val requestTransportKey = extractRequestTransportKey(
                                sharedBaseOrLinkingSessionKey,
                                webExtension,
                                payload.optString("encOneTimeKey")
                            )
                            if (requestTransportKey == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Cannot derive request transport key",
                                )
                                return@post
                            }

                            val message = unwrapBody(
                                requestTransportKey,
                                payload,
                                activeActivity
                            )
                            if (message == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Cannot parse message",
                                )
                                return@post
                            }

                            val response = handleAction(call.request.origin, webExtension, webClientId, message)
                            if (response == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.InternalServerError,
                                    "Missing action listener",
                                )
                                return@post
                            }

                            if (response.first != HttpStatusCode.OK) {
                                respondError(
                                    webClientId,
                                    response.first,
                                    response.second,
                                )
                                return@post
                            }

                            val responseKeys = createResponseTransportKey(sharedBaseOrLinkingSessionKey, requestTransportKey, masterKey, webExtension, activeActivity)
                            if (responseKeys == null) {
                                respondError(
                                    webClientId,
                                    HttpStatusCode.BadRequest,
                                    "Cannot provide a valid response",
                                )
                                return@post
                            }

                            val text = wrapBody(
                                responseKeys,
                                masterKey,
                                webExtension,
                                response.second,
                                activeActivity
                            )

                            respond(webClientId, text, response)

                            webExtension.touch()
                            activeActivity.webExtensionViewModel.save(webExtension, activeActivity)
                        } catch (e: Exception) {
                            DebugInfo.logException("HTTP", "Something went wrong!!!", e)
                            respondError(
                                webClientId,
                                HttpStatusCode.InternalServerError,
                                "Unexpected error during handling post request: ${e.message ?: e.toString()}",
                            )
                            return@post
                        }
                    }
                }
            }

            httpServer?.startSuspend()

            Logger.i("HTTP", "API server started")
            isHttpServerStarting = false
            isHttpServerRunning = true
            return true
        } catch (e: Exception) {
            isHttpServerStarting = false

            DebugInfo.logException("HTTP", e.toString())
            isHttpServerRunning = false
            return false
        }

    }

    fun startAllServersAsync(
        activity: SecureActivity,
        httpServerCallback: HttpServerCallback,
    ): Deferred<Boolean> {

        return CoroutineScope(Dispatchers.IO).async {
            serverMutex.withLock {
                Logger.i("HTTP", "ensure shut down")

                val shutdownOk = shutdownInternal()
                Logger.i("HTTP", "shutdownOk=$shutdownOk")

                if (!isWifiEnabled(activity)) {
                    Logger.w("HTTP", "Wifi not enabled")
                    return@withLock false
                }

                attachUiCallbacks(activity, httpServerCallback)

                var httpServerPort = PreferenceService.getAsInt(PreferenceService.PREF_SERVER_PORT, activity)
                if (httpServerPort <= 0) httpServerPort = DEFAULT_HTTP_SERVER_PORT

                Logger.i("HTTP", "awaiting start")
                val successApiServer = startApiServerInternal(httpServerPort)
                Logger.i("HTTP", "successApiServer = $successApiServer")

                if (successApiServer) {
                    monitorWifiEnablement(activity.applicationContext)
                    serverLog(
                        webClientId = null,
                        msg = "Server started on port $httpServerPort",
                    )
                }

                return@withLock successApiServer
            }
        }

    }

    fun isWifiEnabled(activity: SecureActivity): Boolean {
        val wifi = activity.getSystemService(Context.WIFI_SERVICE) as WifiManager
        return wifi.isWifiEnabled
    }

    private fun unregisterWifiMonitor(context: Context?) {
        val cb = currentNetworkCallback ?: return
        currentNetworkCallback = null
        try {
            val connectivityManager = context?.getSystemService(ConnectivityManager::class.java)
            connectivityManager?.unregisterNetworkCallback(cb)
        } catch (e: Exception) {
            Logger.d("HTTP", "Failed to unregister network callback: ${e.message}")
        }
    }

    private fun monitorWifiEnablement(context: Context) {
        unregisterWifiMonitor(context)

        val networkRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED) // with trusted, we exclude unknown wifi AP
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            // network is available for use
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                if (isHttpServerRunning && !isHttpServerStopping) {
                    serverStatusCallback?.handleOnWifiEstablished()
                }
            }

            // Network capabilities have changed for the network
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                super.onCapabilitiesChanged(network, networkCapabilities)
            }

            // lost network connection
            override fun onLost(network: Network) {
                super.onLost(network)
                if (isHttpServerRunning && !isHttpServerStopping) {
                    serverStatusCallback?.handleOnWifiUnavailable()
                }
            }

            override fun onUnavailable() {
                super.onUnavailable()
                if (isHttpServerRunning && !isHttpServerStopping) {
                    serverStatusCallback?.handleOnWifiUnavailable()
                }
            }
        }

        currentNetworkCallback = networkCallback
        val connectivityManager =
            context.getSystemService(ConnectivityManager::class.java) as ConnectivityManager
        connectivityManager.requestNetwork(networkRequest, networkCallback)
    }

    fun isRunning(): Boolean {
        return isHttpServerRunning
    }

    fun isStarting(): Boolean {
        return isHttpServerStarting
    }

    fun isStopping(): Boolean {
        return isHttpServerStopping
    }

    private suspend fun shutdownInternal(): Boolean {
        linkHttpCallback = null
        requestCredentialHttpCallback = null
        serverStatusCallback = null
        currentActivity = null
        unregisterWifiMonitor(appContext)
        requestThrottle.clear()
        pendingDownloadStore.clear()
        pendingUploadStore.clear()
        TempFileService.unholdVaultBackupFile()?.delete()
        isHttpServerRunning = false

        val serverToStop = httpServer ?: run {
            isHttpServerStopping = false
            return true
        }
        isHttpServerStopping = true

        return try {
            Logger.i("HTTP", "shutdown all")
            serverToStop.stopSuspend(gracePeriodMillis = 100, timeoutMillis = 500)
            Logger.i("HTTP", "shutdown done")
            serverLog(
                webClientId = null,
                msg = "Server stopped",
            )
            true
        } catch (e: Exception) {
            DebugInfo.logException("HTTP", e.toString())
            false
        } finally {
            httpServer = null
            isHttpServerStopping = false
        }
    }

    fun shutdownAllAsync(): Deferred<Boolean> {
        linkHttpCallback = null
        requestCredentialHttpCallback = null
        serverStatusCallback = null
        isHttpServerRunning = false
        if (httpServer != null) {
            isHttpServerStopping = true
        }

        return CoroutineScope(Dispatchers.IO).async {
            serverMutex.withLock {
                shutdownInternal()
            }
        }
    }

    fun createSymmetricKey(context: Context): Key {
        // generate shared base key for AES 128 or if supported AES 256
        val preferredCipherAlgorithm = CipherAlgorithm.getPreferredCipher()
        return SecretService.generateRandomKey(preferredCipherAlgorithm.keyLength / 8, context)
    }

    fun serverLog(
        origin: RequestConnectionPoint? = null,
        webClientId: String? = null,
        msg: String,
    ) {
        val dateTime = Date().toSimpleDateTimeFormat()
        val header = if (webClientId == null && origin == null) {
            dateTime
        }
        else {
            val webClient = webClientId ?: "???-???"
            if (origin != null) {
                val remoteHost = origin.remoteHost
                "$dateTime [$webClient@$remoteHost]"
            }
            else {
                "$dateTime [$webClient]"
            }
        }

        DebugInfo.logServer("$header : $msg")
    }

    private fun extractRequestTransportKey(sharedBaseKey: Key, webExtension: EncWebExtension, encOneTimeKeyBase64: String): Key? {

        val isLinking = !webExtension.linked
        if (isLinking) {
            // During linking phase the stored sharedBaseKey contains the linking session key(previously scanned from QR code)
            return sharedBaseKey
        }
        else {
            val encOneTimeKey = Base64.decode(encOneTimeKeyBase64, Base64.DEFAULT)
            val serverPrivateKey = SecretService.getServerPrivateKey(webExtension.getServerKeyPairAlias()) ?: return null
            Logger.d("HTTP", "encOneTimeKey.size=" + encOneTimeKey.size)

            val decOneTimeKey = SecretService.decryptKeyWithPrivateKey(serverPrivateKey, encOneTimeKey, workaroundMode = true)
            if (!decOneTimeKey.isValid()) {
                Logger.w("HTTP", "decOneTimeKey not valid")
                return null
            }

            return SecretService.conjunctKeys(sharedBaseKey, decOneTimeKey)
        }
    }

    /**
     * Returns first the responseTransportKey second the one-time key as base64
     */
    private fun createResponseTransportKey(linkingSessionKey: Key, requestTransportKey: Key, key: SecretKeyHolder,
                                           webExtension: EncWebExtension, context: Context): Pair<Key, Key>? {
        val oneTimeKey = createSymmetricKey(context)

        val isLinking = !webExtension.linked
        val responseTransportKey = if (isLinking) {
            // During linking sharedBaseKey contains the previously scanned session key
            SecretService.conjunctKeys(linkingSessionKey, oneTimeKey)
        }
        else {
            val sharedBaseKey = SecretService.decryptKey(key, webExtension.sharedBaseKey)
            if (!sharedBaseKey.isValid()) {
                Logger.w("HTTP", "No configured base key")
                return null
            }
            // conjunct the requestTransportKey to the responseTransportKey to have kind of session secret in case oneTimeKeys and sharedBAseKey get revealed
            SecretService.conjunctKeys(sharedBaseKey, oneTimeKey, requestTransportKey)
        }

        return Pair(responseTransportKey, oneTimeKey)
    }

    private fun unwrapBody(transportKey: Key, body: JSONObject, context: Context): JSONObject? {
        val envelope = body.getString("envelope")
        val encEnvelope = Encrypted.fromBase64String(envelope)

        Logger.d("HTTP", "reqTransportKey.length=${transportKey.data.size}")

        val secretKey = SecretService.buildAesKey(transportKey, context)
        val decryptedEnvelope = SecretService.decryptCommonString(secretKey, encEnvelope)
        if (decryptedEnvelope == FAILED_STRING) {
            Logger.w("HTTP", "Invalid envelope")
            return null
        }
        val jsonBody = JSONObject(decryptedEnvelope)
        //Log.d("HTTP","unwrapped request: " + jsonBody.toString(4))

        return jsonBody
    }

    fun getHostNameOrIpAndHandle(context: Context, emphasiseHandle: Boolean = false, getHostNameCallback: (String) -> Unit): String {
        val ipAddress = getIp(context)
        val handle = IpConverter.getHandle(ipAddress)
        if (ipAddress == NO_IP_ADDRESS_AVAILABLE) {
            getHostNameCallback(context.getString(R.string.server_no_wifi))
            return context.getString(R.string.server_no_wifi)
        }
        else {
            getHostName(ipAddress) { hostName ->
                CoroutineScope(Dispatchers.Main).launch {
                    if (hostName != null && hostName != ipAddress) {
                        if (emphasiseHandle) {
                            getHostNameCallback("$handle\n$hostName\n$ipAddress")
                        } else {
                            getHostNameCallback("$hostName\n$handle - $ipAddress")
                        }
                    } else {
                        if (emphasiseHandle) {
                            getHostNameCallback("$handle\n$ipAddress")
                        } else {
                            getHostNameCallback("$handle - $ipAddress")
                        }
                    }
                }
            }
        }

        return "$handle - $ipAddress"
    }

    fun getIp(context: Context): String {
        val wifiManager = context.getSystemService(AppCompatActivity.WIFI_SERVICE) as WifiManager
        return Formatter.formatIpAddress(wifiManager.connectionInfo.ipAddress)

    }

    fun getHostName(ipAddress: String, callback: (String?) -> Unit) {
        if (ipAddress == NO_IP_ADDRESS_AVAILABLE) {
            callback(null)
        }
        else {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val hostName = withContext(Dispatchers.IO) {
                    InetAddress.getByName(ipAddress)
                }.hostName
                callback(hostName.lowercase())
            } catch (e: Exception) {
                Logger.w("HTTP", "Cannot get host name from IP:", e)
                callback(null)
            }
        }
            }
    }


    fun checkWebClientIdFormat(webClientId: String): Boolean {
        return REGEX_WEB_CLIENT_ID.matches(webClientId)
    }

    private fun wrapBody(responseKeys: Pair<Key, Key>, key: SecretKeyHolder, webExtension: EncWebExtension, message: JSONObject, context: Context): String {
        //Log.d("HTTP","plain response: " + message.toString(4))

        val responseTransportKey = responseKeys.first
        val oneTimeKey = responseKeys.second
        val secretKey = SecretService.buildAesKey(responseTransportKey, context)
        val encryptedEnvelope = SecretService.encryptCommonString(EncryptedType(EncryptedType.Types.ENC_WEB_MESSAGE), secretKey, message.toString())
        responseTransportKey.clear()

        val clientPubKeyAsJWK = JSONObject(SecretService.decryptCommonString(key, webExtension.extensionPublicKey))

        val nBase64 = clientPubKeyAsJWK.getString("n")
        val eBase64 = clientPubKeyAsJWK.getString("e")
        val nBytes = Base64.decode(nBase64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val eBytes = Base64.decode(eBase64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        val modulus = BigInteger(1, nBytes)
        val exponent = BigInteger(1, eBytes)


        val clientPublicKey = SecretService.buildRsaPublicKey(modulus, exponent)
        val encOneTimeKey = SecretService.encryptKeyWithPublicKey(clientPublicKey, oneTimeKey)
        val encOneTimeKeyBase64 = Base64.encodeToString(encOneTimeKey, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        val envelope = JSONObject()
        envelope.put("encOneTimeKey", encOneTimeKeyBase64)
        envelope.put("envelope", encryptedEnvelope.toBase64String())
        //Log.d("HTTP","wrapped response: " + envelope.toString(4))

        oneTimeKey.clear()
        responseTransportKey.clear()
        secretKey.destroy()

        return envelope.toString()
    }

    private fun toErrorJson(msg: String): JSONObject {
        val errorJson = JSONObject()
        errorJson.put("error", msg)
        return errorJson
    }

    fun toErrorResponse(httStatusCode: HttpStatusCode, msg: String): Pair<HttpStatusCode, JSONObject> =
        Pair(httStatusCode, toErrorJson(msg))

    private fun handleAction(
        origin: RequestConnectionPoint,
        webExtension: EncWebExtension,
        webClientId: String,
        message: JSONObject,
    ): Pair<HttpStatusCode, JSONObject>? {

        val action = message.get("action")

        serverLog(
            origin = origin,
            webClientId = webClientId,
            msg = "Handling action $action",
        )

        return when (action) {
            "link_app" -> handleLinking(Action.LINKING, webClientId, webExtension, message, origin)
            "request_credential" -> handleRequestCredential(Action.REQUEST_CREDENTIAL, webClientId, webExtension, message, origin)
            else -> Pair(HttpStatusCode.BadRequest, toErrorJson("unknown action: $action"))
        }
    }

    private fun handleLinking(
        action: Action,
        webClientId: String,
        webExtension: EncWebExtension,
        message: JSONObject,
        origin: RequestConnectionPoint,
    ): Pair<HttpStatusCode, JSONObject>? {
        Logger.d("HTTP", "linking ...")
        return linkHttpCallback?.handleHttpRequest(action, webClientId, webExtension, message, origin)
    }

    private fun handleRequestCredential(
        action: Action,
        webClientId: String,
        webExtension: EncWebExtension,
        message: JSONObject,
        origin: RequestConnectionPoint,
    ): Pair<HttpStatusCode, JSONObject>? {
        Logger.d("HTTP", "credential request ...")
        return requestCredentialHttpCallback?.handleHttpRequest(action, webClientId, webExtension, message, origin)
    }

    private suspend fun RoutingContext.respond(
        webClientId: String,
        text: String,
        response: Pair<HttpStatusCode, JSONObject>
    ) {
        requestThrottle.recordSuccess(call.request.origin.remoteAddress)

        serverLog(
            origin = call.request.origin,
            webClientId = webClientId,
            msg = "Respond OK",
        )

        call.respondText(
            text = text,
            contentType = ContentType("application", "json"),
            status = response.first
        )
    }

    private suspend fun RoutingContext.respondFile(
        webClientId: String,
        file: File
    ) {
        requestThrottle.recordSuccess(call.request.origin.remoteAddress)

        serverLog(
            origin = call.request.origin,
            webClientId = webClientId,
            msg = "Respond File ${file.name}",
        )

        call.respondFile(file)
    }

    private suspend fun RoutingContext.respondEncryptedFile(
        webClientId: String,
        fileName: String,
        encryptedPayload: String,
    ) {
        requestThrottle.recordSuccess(call.request.origin.remoteAddress)

        serverLog(
            origin = call.request.origin,
            webClientId = webClientId,
            msg = "Respond Encrypted File $fileName",
        )

        call.respondText(
            text = encryptedPayload,
            contentType = ContentType.Text.Plain,
            status = HttpStatusCode.OK
        )
    }

    private suspend fun RoutingContext.respondIfThrottled(webClientId: String?): Boolean {
        val remainingMillis = requestThrottle.remainingCooldownMillis(call.request.origin.remoteAddress)
        if (remainingMillis <= 0L) {
            return false
        }
        val retryAfterSeconds = maxOf(1L, (remainingMillis + 999L) / 1000L)
        serverLog(
            origin = call.request.origin,
            webClientId = webClientId,
            msg = "Throttled: 429 Too Many Requests (retry after ${retryAfterSeconds}s)",
        )
        call.response.header(HttpHeaders.RetryAfter, retryAfterSeconds.toString())
        call.respondText(
            text = toErrorJson("Too many failed requests").toString(4),
            contentType = ContentType("application", "json"),
            status = HttpStatusCode.TooManyRequests,
        )
        return true
    }

    private suspend fun RoutingContext.respondError(
        webClientId: String?,
        code: HttpStatusCode,
        json: JSONObject,
    ) {
        val clientAddress = call.request.origin.remoteAddress
        if (code.value in 200..299) {
            requestThrottle.recordSuccess(clientAddress)
        } else if (RequestFailureThrottle.shouldThrottleStatus(code.value)) {
            requestThrottle.recordFailure(clientAddress)
        }

        serverLog(
            origin = call.request.origin,
            webClientId = webClientId,
            msg = "Error response: $code - ${json.optString("error")} ",
        )

        call.respondText(
            text = json.toString(4),
            contentType = ContentType("application", "json"),
            status = code
        )
    }

    private suspend fun RoutingContext.respondError(
        webClientId: String?,
        code: HttpStatusCode,
        msg: String,
    ) {
        respondError(webClientId, code, toErrorJson(msg))
    }

    fun generateAndRegisterDownloadKey(
        webClientId: String,
        context: Context,
        withEncryption: Boolean = false,
    ): Pair<String, Key?> {
        val url = generateTransferToken(webClientId, context)

        val downloadSecret = if (withEncryption) createSymmetricKey(context) else null
        pendingDownloadStore.register(url, downloadSecret)

        return Pair(url, downloadSecret)
    }

    fun generateAndRegisterUploadKey(
        webClientId: String,
        context: Context,
    ): Pair<String, Key> {
        val url = generateTransferToken(webClientId, context)
        val uploadSecret = createSymmetricKey(context)
        pendingUploadStore.register(url, uploadSecret)
        return Pair(url, uploadSecret)
    }

    private fun generateTransferToken(webClientId: String, context: Context): String {
        val key = SecretService.generateRandomKey(32, context)
        val keyAsString = key.toBase64String().replace(Regex("[^a-zA-Z0-9]"), "")
        key.clear()
        return "${webClientId}_$keyAsString"
    }

}