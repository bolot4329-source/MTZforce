package com.bluequark.mtzforge.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.File

enum class ShizukuState {
    NOT_INSTALLED,
    NOT_RUNNING,
    NEEDS_PERMISSION,
    READY,
}

data class ShizukuStatus(
    val state: ShizukuState,
    val uid: Int? = null,
    val shizukuVersion: Int? = null,
) {
    val isReady: Boolean get() = state == ShizukuState.READY
}

/**
 * Управляет подключением к Shizuku и вызовами ThemeDonorService (UID 2000 / root).
 */
object ShizukuDonorManager {

    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val PREFS = "theme_keeper"
    private const val KEY_SELECTED_DONOR = "selected_donor_id"
    private const val REQ_CODE = 6041
    private const val SERVICE_VERSION = 56
    private const val BIND_TIMEOUT_MS = 10_000L

    private val _status = MutableStateFlow(ShizukuStatus(ShizukuState.NOT_INSTALLED))
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val callMutex = Mutex()
    @Volatile
    private var listenersRegistered = false
    @Volatile
    private var appContext: Context? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        appContext?.let { refreshStatus(it) }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        appContext?.let { refreshStatus(it) }
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == REQ_CODE) {
            appContext?.let { refreshStatus(it) }
        }
    }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        if (!listenersRegistered) {
            synchronized(this) {
                if (!listenersRegistered) {
                    try {
                        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                        Shizuku.addBinderDeadListener(binderDeadListener)
                        Shizuku.addRequestPermissionResultListener(permissionResultListener)
                        listenersRegistered = true
                    } catch (_: Throwable) { }
                }
            }
        }
        refreshStatus(app)
    }

    fun refreshStatus(ctx: Context): ShizukuStatus {
        val installed = isShizukuInstalled(ctx)
        val result = when {
            !installed -> ShizukuStatus(ShizukuState.NOT_INSTALLED)
            !safePingBinder() -> ShizukuStatus(ShizukuState.NOT_RUNNING)
            else -> {
                val granted = try {
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                } catch (_: Throwable) {
                    false
                }
                if (!granted) {
                    ShizukuStatus(ShizukuState.NEEDS_PERMISSION)
                } else {
                    val uid = try { Shizuku.getUid() } catch (_: Throwable) { null }
                    val ver = try { Shizuku.getVersion() } catch (_: Throwable) { null }
                    ShizukuStatus(ShizukuState.READY, uid = uid, shizukuVersion = ver)
                }
            }
        }
        _status.value = result
        return result
    }

    fun isShizukuInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    fun requestPermission(): Boolean = try {
        if (!safePingBinder()) {
            false
        } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            appContext?.let { refreshStatus(it) }
            true
        } else {
            Shizuku.requestPermission(REQ_CODE)
            true
        }
    } catch (_: Throwable) {
        false
    }

    fun openShizukuApp(ctx: Context): Boolean {
        val launch = ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)
        if (launch != null) {
            return try {
                ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) {
                false
            }
        }
        return try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getSelectedDonorId(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SELECTED_DONOR, null)
            ?.takeIf { DonorMetaParser.isSafeId(it) }

    fun saveSelectedDonorId(ctx: Context, localId: String?) {
        val ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (localId != null && DonorMetaParser.isSafeId(localId)) {
            ed.putString(KEY_SELECTED_DONOR, localId)
        } else {
            ed.remove(KEY_SELECTED_DONOR)
        }
        ed.apply()
    }

    fun backupDir(ctx: Context): File {
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "donor_backups")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    suspend fun listDonors(ctx: Context): Pair<List<DonorTheme>, String?> = withContext(Dispatchers.IO) {
        val st = refreshStatus(ctx)
        if (!st.isReady) return@withContext emptyList<DonorTheme>() to "Shizuku не готов"
        val backupPath = backupDir(ctx).absolutePath
        try {
            val raw = withService(ctx) { svc -> svc.listDonors(backupPath) }
            DonorMetaParser.decodeDonorsResponse(raw)
        } catch (e: Exception) {
            emptyList<DonorTheme>() to (e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun applyIconsToDonor(ctx: Context, localId: String, mtzPath: String): DonorOpResult =
        withContext(Dispatchers.IO) {
            val st = refreshStatus(ctx)
            if (!st.isReady) return@withContext DonorOpResult.Error("Shizuku не запущен или нет разрешения")
            val backupPath = backupDir(ctx).absolutePath
            try {
                val raw = withService(ctx) { svc -> svc.applyIconsToDonor(localId, mtzPath, backupPath) }
                DonorMetaParser.parseOpResponse(raw)
            } catch (e: Exception) {
                DonorOpResult.Error(e.message ?: e.javaClass.simpleName)
            }
        }

    suspend fun restoreDonorIcons(ctx: Context, localId: String): DonorOpResult =
        withContext(Dispatchers.IO) {
            val st = refreshStatus(ctx)
            if (!st.isReady) return@withContext DonorOpResult.Error("Shizuku не запущен или нет разрешения")
            val backupPath = backupDir(ctx).absolutePath
            try {
                val raw = withService(ctx) { svc -> svc.restoreDonorIcons(localId, backupPath) }
                DonorMetaParser.parseOpResponse(raw)
            } catch (e: Exception) {
                DonorOpResult.Error(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun safePingBinder(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    private suspend fun <T> withService(ctx: Context, block: (IThemeDonorService) -> T): T = callMutex.withLock {
        val args = Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, ThemeDonorService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("donor")
            .debuggable(false)
            .version(SERVICE_VERSION)

        val deferred = CompletableDeferred<IThemeDonorService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    deferred.complete(IThemeDonorService.Stub.asInterface(binder))
                } else if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException("Пустой binder от Shizuku"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException("Shizuku-служба отключилась"))
                }
            }
        }

        try {
            Shizuku.bindUserService(args, connection)
            val svc = withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
            block(svc)
        } finally {
            try {
                Shizuku.unbindUserService(args, connection, true)
            } catch (_: Throwable) { }
        }
    }
}
