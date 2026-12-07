package app.contactphotos

import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TgPhoto(val name: String, val path: String)

object Phones {
    /** Last 10 digits: matches 0912..., +98912..., 98912... to the same key. */
    fun key(n: String): String {
        val d = n.filter { it.isDigit() }
        return if (d.length > 10) d.takeLast(10) else d
    }
}

class TelegramClient(private val ctx: Context) {
    val state = MutableStateFlow<TdApi.AuthorizationState?>(null)
    private var client: Client? = null
    private var apiId = 0
    private var apiHash = ""

    fun start(apiId: Int, apiHash: String) {
        this.apiId = apiId
        this.apiHash = apiHash
        if (client != null) return
        try { Client.execute(TdApi.SetLogVerbosityLevel(0)) } catch (_: Throwable) {}
        client = Client.create(Client.ResultHandler { obj -> onUpdate(obj) }, null, null)
    }

    private fun onUpdate(obj: TdApi.Object) {
        if (obj is TdApi.UpdateAuthorizationState) {
            val s = obj.authorizationState
            if (s is TdApi.AuthorizationStateWaitTdlibParameters) sendParams()
            state.value = s
        }
    }

    private fun sendParams() {
        val p = TdApi.SetTdlibParameters()
        p.databaseDirectory = File(ctx.filesDir, "td").absolutePath
        p.filesDirectory = File(ctx.filesDir, "tdfiles").absolutePath
        p.databaseEncryptionKey = ByteArray(0)
        p.useFileDatabase = true
        p.useChatInfoDatabase = true
        p.useMessageDatabase = false
        p.useSecretChats = false
        p.apiId = apiId
        p.apiHash = apiHash
        p.systemLanguageCode = "fa"
        p.deviceModel = Build.MODEL
        p.systemVersion = Build.VERSION.RELEASE
        p.applicationVersion = "1.0"
        TdBridge.send(client, p, TdBridge.Callback { })
    }

    suspend fun call(request: Any): TdApi.Object = suspendCancellableCoroutine { cont ->
        TdBridge.send(client, request, TdBridge.Callback { r ->
            if (r is TdApi.Error) cont.resumeWithException(Exception("${r.code}: ${r.message}"))
            else cont.resume(r)
        })
    }

    /** Downloads profile photos of the user's Telegram contacts. Key = last 10 digits of phone. */
    suspend fun fetchPhotos(onProgress: (Int, Int) -> Unit): Map<String, TgPhoto> = coroutineScope {
        val ids = (call(TdApi.GetContacts()) as TdApi.Users).userIds
        val result = ConcurrentHashMap<String, TgPhoto>()
        val sem = Semaphore(6)
        var done = 0
        ids.map { id ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    try {
                        val u = call(TdApi.GetUser(id)) as TdApi.User
                        val ph = u.profilePhoto
                        if (ph != null && u.phoneNumber.isNotEmpty()) {
                            // Prefer the largest size Telegram has; fall back to the 640px one.
                            var fileId = ph.big.id
                            try {
                                val fi = call(TdApi.GetUserFullInfo(id)) as TdApi.UserFullInfo
                                val best = fi.photo?.sizes?.maxByOrNull { it.width * it.height }
                                if (best != null) fileId = best.photo.id
                            } catch (_: Exception) {
                            }
                            val f = call(TdApi.DownloadFile(fileId, 1, 0, 0, true)) as TdApi.File
                            if (f.local.isDownloadingCompleted && f.local.path.isNotEmpty()) {
                                val k = Phones.key(u.phoneNumber)
                                if (k.length >= 7) result[k] = TgPhoto("${u.firstName} ${u.lastName}".trim(), f.local.path)
                            }
                        }
                    } catch (_: Exception) {
                    }
                    synchronized(this@TelegramClient) { done++; onProgress(done, ids.size) }
                }
            }
        }.awaitAll()
        result
    }
}
