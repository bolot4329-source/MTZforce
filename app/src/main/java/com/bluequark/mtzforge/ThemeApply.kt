package com.bluequark.mtzforge

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Состояние системного приложения «Темы» Xiaomi (com.android.thememanager). */
data class ThemeManagerStatus(
    val installed: Boolean,
    val versionName: String?,
    val versionCode: Long,
    val isUpdatedSystemApp: Boolean,
    val directApplyAvailable: Boolean,
    val directApplyComponent: ComponentName?,
    val shizukuInstalled: Boolean,
)

/** Чего не хватает для применения значков через тему-донора на HyperOS 4. */
enum class DonorSetupReason {
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    SHIZUKU_NEEDS_PERMISSION,
    NO_DONOR_THEMES,
}

/** Результат попытки применить собранный .mtz в системном приложении «Темы». */
sealed class ApplyResult {
    data object Opened : ApplyResult()
    data class DonorPrepared(
        val donorTitle: String,
        val openedCustomize: Boolean,
        val hasSystemModules: Boolean,
    ) : ApplyResult()
    data class ThemesUpdatedNoApi(
        val versionName: String?,
        val canUninstallUpdates: Boolean,
        val donorReason: DonorSetupReason? = null,
    ) : ApplyResult()
    data object ThemesNotInstalled : ApplyResult()
    data class Failed(val reason: String) : ApplyResult()
}

/** Живая статистика службы удержания темы. */
data class KeeperStats(
    val enabled: Boolean,
    val running: Boolean,
    val blockedCount: Int,
    val lastBlockedAt: Long,
    val lastBlockedAction: String?,
    val lastWasOrdered: Boolean,
    val startedAt: Long,
    val needsAttention: Boolean,
)

/**
 * Применение темы в HyperOS и надёжное удержание от сброса:
 * - проверяем реальную совместимость com.android.thememanager (наличие ApplyThemeForScreenshot),
 * - сохраняем .mtz в Загрузки/MTZ Forge,
 * - перехватываем системные проверки CHECK_TIME_UP и отслеживаем живость службы.
 */
object ThemeApply {

    const val FOLDER = "MTZ Forge"
    const val THEME_PKG = "com.android.thememanager"
    const val GETAPPS_PKG = "com.xiaomi.mipicks"
    const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

    private val APPLY_COMPONENTS = listOf(
        ComponentName(THEME_PKG, "com.android.thememanager.ApplyThemeForScreenshot"),
        ComponentName(THEME_PKG, "com.android.thememanager.activity.ApplyThemeForScreenshot"),
    )

    private const val PREFS = "theme_keeper"
    private const val KEY_KEEP = "keep"
    private const val KEY_BLOCKED_COUNT = "blocked_count"
    private const val KEY_LAST_BLOCKED_AT = "last_blocked_at"
    private const val KEY_LAST_BLOCKED_ACTION = "last_blocked_action"
    private const val KEY_LAST_WAS_ORDERED = "last_was_ordered"
    private const val KEY_STARTED_AT = "started_at"
    private const val KEY_NEEDS_ATTENTION = "needs_attention"
    private const val KEY_LAST_THEME_PATH = "last_theme_path"

    private const val WATCHDOG_INTERVAL_MS = 45L * 60L * 1000L
    private const val WATCHDOG_REQ_PERIODIC = 4101
    private const val WATCHDOG_REQ_QUICK = 4102

    private val _statsVersion = MutableStateFlow(0L)
    val statsVersion: StateFlow<Long> = _statsVersion.asStateFlow()

    internal fun sanitizeFileName(title: String): String =
        title.trim().ifBlank { "theme" }.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    internal fun formatTime(millis: Long): String {
        if (millis <= 0L) return "—"
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    }

    internal fun formatDateTime(millis: Long): String {
        if (millis <= 0L) return "—"
        return SimpleDateFormat("dd.MM в HH:mm", Locale.getDefault()).format(Date(millis))
    }

    /** Проверяет, установлена ли совместимая версия «Тем» с открытым ApplyThemeForScreenshot. */
    fun inspectThemeManager(ctx: Context): ThemeManagerStatus {
        val pm = ctx.packageManager
        val pkgInfo = try { pm.getPackageInfo(THEME_PKG, 0) } catch (_: Exception) { null }
        val shizuku = try { pm.getPackageInfo(SHIZUKU_PKG, 0); true } catch (_: Exception) { false }
        if (pkgInfo == null) {
            return ThemeManagerStatus(
                installed = false,
                versionName = null,
                versionCode = 0L,
                isUpdatedSystemApp = false,
                directApplyAvailable = false,
                directApplyComponent = null,
                shizukuInstalled = shizuku,
            )
        }
        val appInfo = pkgInfo.applicationInfo
        val isUpdated = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        val vCode = if (Build.VERSION.SDK_INT >= 28) pkgInfo.longVersionCode else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
        val matched = APPLY_COMPONENTS.firstOrNull { cn ->
            val ri = try { pm.resolveActivity(Intent().setComponent(cn), 0) } catch (_: Exception) { null }
            val ai = ri?.activityInfo
            ai != null && ai.exported && ai.enabled && ai.permission.isNullOrEmpty()
        }
        return ThemeManagerStatus(
            installed = true,
            versionName = pkgInfo.versionName,
            versionCode = vCode,
            isUpdatedSystemApp = isUpdated,
            directApplyAvailable = matched != null,
            directApplyComponent = matched,
            shizukuInstalled = shizuku,
        )
    }

    /**
     * Сохраняет тему в «Загрузки/MTZ Forge/». Имя всегда новое (с датой и временем):
     * так нет конфликтов в MediaStore и «Темы» не возьмут старую копию из кэша.
     * Возвращает абсолютный путь к файлу.
     */
    fun saveToDownloads(ctx: Context, title: String, write: (OutputStream) -> Unit): String {
        val safe = sanitizeFileName(title)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "${safe}_$stamp.mtz"
        if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("Нужен Android 10 или новее")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Не удалось создать файл в «Загрузках»")
        try {
            cr.openOutputStream(uri)?.use(write) ?: throw IllegalStateException("Не удалось открыть файл для записи")
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) { }
            throw e
        }
        val path = realPath(ctx, uri) ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "$FOLDER/$name"
        ).absolutePath
        saveLastThemePath(ctx, path)
        return path
    }

    @Suppress("DEPRECATION")
    private fun realPath(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }

    fun saveLastThemePath(ctx: Context, path: String?) {
        val ed = prefs(ctx).edit()
        if (path.isNullOrBlank()) ed.remove(KEY_LAST_THEME_PATH) else ed.putString(KEY_LAST_THEME_PATH, path)
        ed.apply()
    }

    fun getLastThemePath(ctx: Context): String? =
        prefs(ctx).getString(KEY_LAST_THEME_PATH, null)?.takeIf { it.isNotBlank() }

    /** Открывает «Темы» с нашим файлом и возвращает точную причину, если система заблокировала запуск. */
    fun apply(ctx: Context, path: String): ApplyResult {
        val status = inspectThemeManager(ctx)
        if (!status.installed) return ApplyResult.ThemesNotInstalled
        val target = status.directApplyComponent
            ?: return ApplyResult.ThemesUpdatedNoApi(status.versionName, status.isUpdatedSystemApp)
        return try {
            val i = Intent()
                .setComponent(target)
                .putExtra("theme_file_path", path)
                .putExtra("api_called_from", THEME_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            ApplyResult.Opened
        } catch (e: SecurityException) {
            ApplyResult.ThemesUpdatedNoApi(status.versionName, status.isUpdatedSystemApp)
        } catch (e: Exception) {
            ApplyResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Открывает страницу системного приложения «Темы» (там находится кнопка «Удалить обновления»). */
    fun openThemeManagerInfo(ctx: Context): Boolean = tryStart(
        ctx,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$THEME_PKG"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    /** Открывает приложение «Темы». */
    fun openThemesApp(ctx: Context): Boolean {
        val launch = ctx.packageManager.getLaunchIntentForPackage(THEME_PKG) ?: return false
        return tryStart(ctx, launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Открывает экран «Компоненты» (Настройка темы) в приложении «Темы», где выбираются «Значки». */
    fun openCustomizeThemes(ctx: Context): Boolean {
        val deeplink = Intent(Intent.ACTION_VIEW, Uri.parse("theme://zhuti.xiaomi.com/customize"))
            .setPackage(THEME_PKG)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(ctx, deeplink)) return true
        val direct = Intent()
            .setComponent(ComponentName(THEME_PKG, "com.android.thememanager.mine.local.customize.ComponentActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStart(ctx, direct)) return true
        return openThemesApp(ctx)
    }

    /** Открывает GetApps, чтобы отключить автообновление «Тем». */
    fun openGetApps(ctx: Context): Boolean {
        val launch = ctx.packageManager.getLaunchIntentForPackage(GETAPPS_PKG)
        if (launch != null && tryStart(ctx, launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return true
        return tryStart(
            ctx,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$GETAPPS_PKG"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    // ---------------------------------------------------------------- удержание темы (Щит 2.0)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bumpStats() {
        _statsVersion.value = System.currentTimeMillis()
    }

    fun getKeeperStats(ctx: Context): KeeperStats {
        val p = prefs(ctx)
        return KeeperStats(
            enabled = p.getBoolean(KEY_KEEP, false),
            running = ThemeKeeperService.running.value,
            blockedCount = p.getInt(KEY_BLOCKED_COUNT, 0),
            lastBlockedAt = p.getLong(KEY_LAST_BLOCKED_AT, 0L),
            lastBlockedAction = p.getString(KEY_LAST_BLOCKED_ACTION, null),
            lastWasOrdered = p.getBoolean(KEY_LAST_WAS_ORDERED, true),
            startedAt = p.getLong(KEY_STARTED_AT, 0L),
            needsAttention = p.getBoolean(KEY_NEEDS_ATTENTION, false),
        )
    }

    internal fun recordStarted(ctx: Context) {
        prefs(ctx).edit()
            .putLong(KEY_STARTED_AT, System.currentTimeMillis())
            .putBoolean(KEY_NEEDS_ATTENTION, false)
            .apply()
        bumpStats()
    }

    internal fun recordNeedsAttention(ctx: Context, needs: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_NEEDS_ATTENTION, needs).apply()
        bumpStats()
    }

    internal fun recordBlocked(ctx: Context, action: String, ordered: Boolean) {
        val p = prefs(ctx)
        val count = p.getInt(KEY_BLOCKED_COUNT, 0) + 1
        p.edit()
            .putInt(KEY_BLOCKED_COUNT, count)
            .putLong(KEY_LAST_BLOCKED_AT, System.currentTimeMillis())
            .putString(KEY_LAST_BLOCKED_ACTION, action)
            .putBoolean(KEY_LAST_WAS_ORDERED, ordered)
            .apply()
        bumpStats()
    }

    fun resetKeeperStats(ctx: Context) {
        prefs(ctx).edit()
            .putInt(KEY_BLOCKED_COUNT, 0)
            .putLong(KEY_LAST_BLOCKED_AT, 0L)
            .remove(KEY_LAST_BLOCKED_ACTION)
            .apply()
        bumpStats()
    }

    /** При открытии приложения: если удержание включено, а служба выгружена — запустить снова. */
    fun ensureKeeper(ctx: Context) {
        if (!isKeepOn(ctx)) return
        scheduleWatchdog(ctx)
        startKeeperSafe(ctx, fromUser = true)
    }

    fun isKeepOn(ctx: Context) = prefs(ctx).getBoolean(KEY_KEEP, false)

    fun setKeep(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_KEEP, on).putBoolean(KEY_NEEDS_ATTENTION, false).apply()
        val i = Intent(ctx, ThemeKeeperService::class.java)
        if (on) {
            scheduleWatchdog(ctx)
            startKeeperSafe(ctx, fromUser = true)
        } else {
            cancelWatchdog(ctx)
            cancelRecoveryNotification(ctx)
            ctx.stopService(i)
        }
        bumpStats()
    }

    /**
     * Безопасный запуск службы удержания.
     * На Android 15–16 фоновый запуск FGS (например после перезагрузки) может быть запрещён системой —
     * в этом случае показываем понятное уведомление, чтобы включить щит одним касанием.
     */
    fun startKeeperSafe(ctx: Context, fromUser: Boolean): Boolean {
        return try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ThemeKeeperService::class.java))
            true
        } catch (_: Exception) {
            recordNeedsAttention(ctx, true)
            if (!fromUser) postRecoveryNotification(ctx)
            false
        }
    }

    fun scheduleWatchdog(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = watchdogPendingIntent(ctx, WATCHDOG_REQ_PERIODIC)
        try {
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + WATCHDOG_INTERVAL_MS,
                WATCHDOG_INTERVAL_MS,
                pi
            )
        } catch (_: Exception) { }
    }

    fun scheduleQuickRecovery(ctx: Context, delayMs: Long = 4_000L) {
        if (!isKeepOn(ctx)) return
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = watchdogPendingIntent(ctx, WATCHDOG_REQ_QUICK)
        try {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pi)
        } catch (_: Exception) { }
    }

    fun cancelWatchdog(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            am.cancel(watchdogPendingIntent(ctx, WATCHDOG_REQ_PERIODIC))
            am.cancel(watchdogPendingIntent(ctx, WATCHDOG_REQ_QUICK))
        } catch (_: Exception) { }
    }

    private fun watchdogPendingIntent(ctx: Context, reqCode: Int): PendingIntent {
        val i = Intent(ctx, ThemeWatchdogReceiver::class.java).setAction(ThemeKeeperService.ACTION_WATCHDOG)
        return PendingIntent.getBroadcast(
            ctx, reqCode, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    internal fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(ThemeKeeperService.CHANNEL, "Удержание темы", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Постоянное тихое уведомление службы защиты темы от сброса"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(ThemeKeeperService.ALERT_CHANNEL, "Восстановление защиты темы", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Напоминание, если HyperOS остановила щит после перезагрузки или выгрузки"
            }
        )
    }

    internal fun postRecoveryNotification(ctx: Context) {
        try {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val open = PendingIntent.getActivity(
                ctx, 1002,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = NotificationCompat.Builder(ctx, ThemeKeeperService.ALERT_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Щит темы остановлен системой")
                .setContentText("Нажмите, чтобы снова включить удержание темы HyperOS")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            nm.notify(ThemeKeeperService.ALERT_NOTIFICATION_ID, n)
        } catch (_: Exception) { }
    }

    internal fun cancelRecoveryNotification(ctx: Context) {
        try {
            ctx.getSystemService(NotificationManager::class.java)?.cancel(ThemeKeeperService.ALERT_NOTIFICATION_ID)
        } catch (_: Exception) { }
    }

    fun isIgnoringBattery(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

    @SuppressLint("BatteryLife")
    fun requestBattery(ctx: Context) {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!tryStart(ctx, i)) openAppDetails(ctx)
    }

    /** Автозапуск в «Безопасности» Xiaomi. */
    fun openAutostart(ctx: Context) {
        val i = Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!tryStart(ctx, i)) openAppDetails(ctx)
    }

    /** Настройки значков рабочего стола (там выключается «Фоновый цвет» — сиреневая подложка). */
    fun openIconSettings(ctx: Context): Boolean {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.miui.home", "com.miui.home.settings.IconCustomizeActivity")),
            Intent("miui.intent.action.ICON_PANEL"),
            Intent().setComponent(ComponentName("com.miui.home", "com.miui.home.settings.MiuiHomeSettingActivity")),
            Intent(Settings.ACTION_HOME_SETTINGS),
        )
        return candidates.any { tryStart(ctx, Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun openAppDetails(ctx: Context) {
        tryStart(
            ctx,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun tryStart(ctx: Context, i: Intent): Boolean = try { ctx.startActivity(i); true } catch (_: Exception) { false }
}

/**
 * Удерживающая служба. HyperOS раз в 2 часа рассылает сигнал CHECK_TIME_UP,
 * по которому системный ThemeReceiver проверяет подпись и откатывает стороннюю тему.
 * Мы перехватываем сигнал с приоритетом 999 (выше системного 0) и обрываем цепочку.
 */
class ThemeKeeperService : Service() {

    private var registered = false

    private val blocker = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val ordered = isOrderedBroadcast
            if (ordered) try { abortBroadcast() } catch (_: Exception) { }
            ThemeApply.recordBlocked(context, intent.action ?: "unknown", ordered)
            updateNotification()
        }
    }

    private fun buildNotification(): Notification {
        val stats = ThemeApply.getKeeperStats(this)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = if (stats.blockedCount > 0) {
            "Отражено проверок: ${stats.blockedCount} · последняя в ${ThemeApply.formatTime(stats.lastBlockedAt)}"
        } else {
            "Защищает применённую тему HyperOS от автоматического сброса"
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("MTZ Forge · щит темы активен")
            .setContentText(body)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) { }
    }

    override fun onCreate() {
        super.onCreate()
        ThemeApply.ensureChannels(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
        } catch (_: Exception) {
            ThemeApply.recordNeedsAttention(this, true)
            ThemeApply.postRecoveryNotification(this)
            _running.value = false
            stopSelf()
            return
        }

        ThemeApply.cancelRecoveryNotification(this)
        ThemeApply.recordStarted(this)
        _running.value = true

        if (!registered) {
            val f = IntentFilter().apply {
                addAction("miui.intent.action.CHECK_TIME_UP")
                addAction("miui.intent.action.CHECK_THEME_UPDATE")
                addAction("com.android.thememanager.action.ACTION_THEME_TRIAL_EXPIRED")
                priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
            }
            ContextCompat.registerReceiver(this, blocker, f, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        ThemeApply.scheduleWatchdog(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateNotification()
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (ThemeApply.isKeepOn(this)) {
            ThemeApply.scheduleQuickRecovery(this, 3_000L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (registered) try { unregisterReceiver(blocker) } catch (_: Exception) { }
        registered = false
        _running.value = false
        if (ThemeApply.isKeepOn(this)) {
            ThemeApply.scheduleQuickRecovery(this, 5_000L)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL = "theme_keeper"
        const val ALERT_CHANNEL = "theme_keeper_alert"
        const val NOTIFICATION_ID = 1001
        const val ALERT_NOTIFICATION_ID = 1002
        const val ACTION_WATCHDOG = "com.bluequark.mtzforge.ACTION_THEME_WATCHDOG"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()
    }
}

/** Периодический сторож: проверяет, не выгрузила ли HyperOS службу удержания. */
class ThemeWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ThemeApply.isKeepOn(context)) {
            ThemeApply.cancelWatchdog(context)
            return
        }
        if (!ThemeKeeperService.running.value) {
            ThemeApply.startKeeperSafe(context, fromUser = false)
        }
    }
}

/** После перезагрузки или обновления приложения восстанавливаем щит и сторожа. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        if (!ThemeApply.isKeepOn(context)) return
        ThemeApply.scheduleWatchdog(context)
        ThemeApply.startKeeperSafe(context, fromUser = false)
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
        )
    }
}
