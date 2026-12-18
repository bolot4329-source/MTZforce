package com.bluequark.mtzforge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bluequark.mtzforge.ApplyResult
import com.bluequark.mtzforge.DiagRow
import com.bluequark.mtzforge.DonorSetupReason
import com.bluequark.mtzforge.ThemeApply
import com.bluequark.mtzforge.ThemeKeeperService
import com.bluequark.mtzforge.ThemeManagerStatus
import com.bluequark.mtzforge.shizuku.DonorTheme
import com.bluequark.mtzforge.shizuku.ShizukuDonorManager
import com.bluequark.mtzforge.shizuku.ShizukuState
import com.bluequark.mtzforge.shizuku.ShizukuStatus
import java.io.File

private val ShieldGreen = Color(0xFF22C55E)
private val ShieldAmber = Color(0xFFF59E0B)
private val ShieldMuted = Color(0xFF94A3B8)

/** Центр применения темы, проверки «Тем» HyperOS и удержания темы от сброса. */
@Composable
fun ApplyDialog(
    lastPath: String?,
    themeStatus: ThemeManagerStatus?,
    shizukuStatus: ShizukuStatus,
    donors: List<DonorTheme>,
    selectedDonorId: String?,
    donorsLoading: Boolean,
    donorsError: String?,
    onRefreshStatus: () -> Unit,
    onRefreshDonors: () -> Unit,
    onRequestShizuku: () -> Unit,
    onSelectDonor: (String) -> Unit,
    onRestoreDonor: (String) -> Unit,
    onReapply: () -> Unit,
    onDiagnose: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val running by ThemeKeeperService.running.collectAsState()
    val statsVersion by ThemeApply.statsVersion.collectAsState()
    var battery by remember { mutableStateOf(ThemeApply.isIgnoringBattery(ctx)) }
    var iconHint by remember { mutableStateOf(false) }

    val stats = remember(running, statsVersion) { ThemeApply.getKeeperStats(ctx) }
    val status = themeStatus ?: remember { ThemeApply.inspectThemeManager(ctx) }
    val hyperOs4Ready = !status.directApplyAvailable && shizukuStatus.isReady && donors.isNotEmpty()
    val selectedDonor = donors.firstOrNull { it.localId == selectedDonorId } ?: donors.firstOrNull()

    LifecycleResumeEffect(Unit) {
        battery = ThemeApply.isIgnoringBattery(ctx)
        onRefreshStatus()
        onPauseOrDispose { }
    }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        ThemeApply.setKeep(ctx, true)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Применение и защита темы") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // ---- Блок 1: совместимость системного приложения «Темы»
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                Modifier.size(10.dp).clip(CircleShape).background(
                                    when {
                                        status.directApplyAvailable || hyperOs4Ready -> ShieldGreen
                                        status.installed -> ShieldAmber
                                        else -> ShieldMuted
                                    }
                                )
                            )
                            Text(
                                text = "Темы HyperOS" + (status.versionName?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        when {
                            !status.installed -> {
                                Text(
                                    "Системное приложение Xiaomi «Темы» не найдено. Сборка .mtz работает, но применять темы нужно на смартфоне Xiaomi/POCO/Redmi.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            status.directApplyAvailable -> {
                                Text(
                                    "Прямое применение .mtz доступно. Чтобы оно не пропало, отключите автообновление «Тем» в GetApps.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            else -> {
                                if (status.isUpdatedSystemApp) {
                                    Text(
                                        "Обновление «Тем» закрыло прямой запуск .mtz. Можно откатить обновления «Тем» или использовать режим HyperOS 4 через Shizuku ниже.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = { ThemeApply.openThemeManagerInfo(ctx) },
                                            modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                        ) {
                                            Text("Откатить «Темы»", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        OutlinedButton(
                                            onClick = { ThemeApply.openGetApps(ctx) },
                                            modifier = Modifier.weight(1f),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                        ) {
                                            Text("GetApps", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                } else {
                                    Text(
                                        "Режим HyperOS 4 (без root): значки подставляются через Shizuku в бесплатную тему-донора из магазина «Тем» и применяются в разделе «Компоненты → Значки».",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                // ---- Блок Shizuku и выбора темы-донора
                                when (shizukuStatus.state) {
                                    ShizukuState.NOT_INSTALLED -> {
                                        Text(
                                            "Shizuku не установлен. Установите Shizuku и запустите его через «Отладку по Wi-Fi».",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Button(
                                            onClick = { ShizukuDonorManager.openShizukuApp(ctx) },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Скачать Shizuku")
                                        }
                                    }
                                    ShizukuState.NOT_RUNNING -> {
                                        Text(
                                            "Shizuku установлен, но служба не запущена. Откройте Shizuku и нажмите «Запустить» (через Отладку по Wi-Fi).",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Button(
                                            onClick = { ShizukuDonorManager.openShizukuApp(ctx) },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Открыть Shizuku")
                                        }
                                    }
                                    ShizukuState.NEEDS_PERMISSION -> {
                                        Text(
                                            "Shizuku работает — осталось разрешить доступ для MTZ Forge.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Button(
                                            onClick = onRequestShizuku,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Разрешить доступ Shizuku")
                                        }
                                    }
                                    ShizukuState.READY -> {
                                        val uidText = when (shizukuStatus.uid) {
                                            0 -> "Root"
                                            2000 -> "ADB · UID 2000"
                                            null -> "активен"
                                            else -> "UID ${shizukuStatus.uid}"
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                "Shizuku готов ($uidText)",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(
                                                onClick = onRefreshDonors,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    if (donorsLoading) "Поиск…" else "Обновить",
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }

                                        if (donorsError != null) {
                                            Text(
                                                donorsError,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }

                                        if (donors.isEmpty() && !donorsLoading) {
                                            Text(
                                                "Подходящая тема-донор не найдена. Откройте магазин «Тем» и скачайте любую бесплатную тему (применять её не нужно), затем нажмите «Обновить».",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Button(
                                                onClick = { ThemeApply.openThemesApp(ctx) },
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text("Открыть магазин «Тем»")
                                            }
                                        } else if (donors.isNotEmpty()) {
                                            Text(
                                                "Тема-донор для значков:",
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                            donors.forEach { donor ->
                                                val chosen = donor.localId == selectedDonor?.localId
                                                Row(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .clickable { onSelectDonor(donor.localId) }
                                                        .padding(vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    RadioButton(
                                                        selected = chosen,
                                                        onClick = { onSelectDonor(donor.localId) }
                                                    )
                                                    Column(Modifier.weight(1f)) {
                                                        Text(
                                                            donor.title,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        val badge = if (donor.patched) "подменена вашими значками" else "оригинальные значки"
                                                        val authorPart = donor.author.takeIf { it.isNotBlank() }?.let { "$it · " } ?: ""
                                                        Text(
                                                            "$authorPart$badge",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedButton(
                                                    onClick = { ThemeApply.openCustomizeThemes(ctx) },
                                                    modifier = Modifier.weight(1f),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                                ) {
                                                    Text("«Темы → Значки»", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                if (selectedDonor?.hasBackup == true) {
                                                    OutlinedButton(
                                                        onClick = { onRestoreDonor(selectedDonor.localId) },
                                                        modifier = Modifier.weight(1f),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                                                    ) {
                                                        Text("Вернуть оригинал", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ---- Блок 2: щит от сброса темы
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(
                                        Modifier.size(10.dp).clip(CircleShape).background(
                                            when {
                                                stats.enabled && stats.running -> ShieldGreen
                                                stats.enabled -> ShieldAmber
                                                else -> ShieldMuted
                                            }
                                        )
                                    )
                                    Text("Щит от сброса темы", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                }
                                val shieldDesc = when {
                                    stats.enabled && stats.running && stats.blockedCount > 0 ->
                                        "Активен · отражено проверок: ${stats.blockedCount} (последняя ${ThemeApply.formatDateTime(stats.lastBlockedAt)})"
                                    stats.enabled && stats.running ->
                                        "Активен · перехватывает системную проверку HyperOS (раз в 2 часа)"
                                    stats.enabled ->
                                        "Включён, но остановлен системой — нажмите «Перезапустить щит»"
                                    else ->
                                        "Выключен · без щита HyperOS может откатить стороннюю тему"
                                }
                                Text(
                                    shieldDesc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = stats.enabled,
                                onCheckedChange = { on ->
                                    if (on && Build.VERSION.SDK_INT >= 33 &&
                                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        ThemeApply.setKeep(ctx, on)
                                    }
                                }
                            )
                        }

                        if (stats.enabled && !stats.running) {
                            FilledTonalButton(
                                onClick = { ThemeApply.ensureKeeper(ctx) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Перезапустить щит сейчас")
                            }
                        }

                        Text(
                            "Чтобы HyperOS не выгружала щит в фоне:",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { ThemeApply.requestBattery(ctx) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text(if (battery) "Батарея ✓" else "Батарея", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = { ThemeApply.openAutostart(ctx) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                            ) {
                                Text("Автозапуск", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text(
                            "Совет: закрепите MTZ Forge «замочком» в списке недавних приложений — так система не остановит щит при очистке памяти.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // ---- Блок 3: действия с темой и значками
                if (lastPath != null) {
                    val fileName = File(lastPath).name
                    FilledTonalButton(onClick = onReapply, modifier = Modifier.fillMaxWidth()) {
                        Text("Применить последнюю тему")
                    }
                    Text(
                        "Файл: $fileName",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalButton(onClick = onDiagnose, modifier = Modifier.fillMaxWidth()) {
                    Text("Проверить значки на телефоне")
                }
                OutlinedButton(
                    onClick = { iconHint = true; ThemeApply.openIconSettings(ctx) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Убрать цветную подложку значков")
                }
                if (iconHint) {
                    Text(
                        "Если значки стали одного цвета с чёрным логотипом — это настройка HyperOS «Фоновый цвет» значков. " +
                                "Выберите вариант без заливки («По умолчанию»). " +
                                "Если окно не открылось: Настройки рабочего стола → Значки.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } }
    )
}

/** Понятное окно, когда для применения на HyperOS 4 нужен Shizuku / тема-донор (или откат «Тем» на HyperOS 3). */
@Composable
fun ThemeUpdateRequiredDialog(
    info: ApplyResult.ThemesUpdatedNoApi,
    lastPath: String?,
    onRequestShizuku: () -> Unit,
    onDismiss: () -> Unit,
    onOpenCenter: () -> Unit,
) {
    val ctx = LocalContext.current
    val fileName = lastPath?.let { File(it).name }
    val title = when (info.donorReason) {
        DonorSetupReason.SHIZUKU_NOT_INSTALLED -> "Нужен Shizuku для HyperOS 4"
        DonorSetupReason.SHIZUKU_NOT_RUNNING -> "Запустите службу Shizuku"
        DonorSetupReason.SHIZUKU_NEEDS_PERMISSION -> "Нужно разрешение Shizuku"
        DonorSetupReason.NO_DONOR_THEMES -> "Нужна бесплатная тема-донор"
        null -> "Обновились системные «Темы»"
    }
    val body = when (info.donorReason) {
        DonorSetupReason.SHIZUKU_NOT_INSTALLED ->
            "В «Темах» HyperOS 4 (${info.versionName ?: "новой версии"}) прямой импорт .mtz закрыт.\n\n" +
                    "Чтобы ставить значки без root:\n" +
                    "1. Установите Shizuku и запустите через «Отладку по Wi-Fi».\n" +
                    "2. Вернитесь в MTZ Forge и нажмите «Применить последнюю тему»."
        DonorSetupReason.SHIZUKU_NOT_RUNNING ->
            "Служба Shizuku сейчас остановлена (после перезагрузки её нужно запускать заново).\n\n" +
                    "Откройте Shizuku, запустите через «Отладку по Wi-Fi», вернитесь сюда и нажмите «Применить последнюю тему»."
        DonorSetupReason.SHIZUKU_NEEDS_PERMISSION ->
            "Shizuku запущен, но у MTZ Forge пока нет разрешения.\n\n" +
                    "Нажмите «Разрешить доступ», а затем повторите применение."
        DonorSetupReason.NO_DONOR_THEMES ->
            "Для обхода проверки подписи на HyperOS 4 нужна любая бесплатная тема из официального магазина Xiaomi.\n\n" +
                    "1. Откройте «Темы» и скачайте любую бесплатную тему.\n" +
                    "2. Вернитесь в MTZ Forge и нажмите «Применить последнюю тему»."
        null -> if (info.canUninstallUpdates) {
            "В новой версии «Тем» (${info.versionName ?: "установленной"}) Xiaomi убрала прямой запуск .mtz.\n\n" +
                    "Откройте свойства «Тем» → «Удалить обновления» или настройте режим HyperOS 4 через Shizuku в Центре защиты."
        } else {
            "Во встроенной версии «Тем» (${info.versionName ?: "текущей"}) прямой импорт .mtz закрыт. Настройте Shizuku и тему-донора в «Центре защиты»."
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    buildString {
                        append("Тема собрана и сохранена в Загрузки/${ThemeApply.FOLDER}")
                        if (fileName != null) append(" ($fileName)")
                        append(".")
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            when (info.donorReason) {
                DonorSetupReason.SHIZUKU_NOT_INSTALLED,
                DonorSetupReason.SHIZUKU_NOT_RUNNING -> {
                    Button(onClick = { ShizukuDonorManager.openShizukuApp(ctx); onDismiss() }) {
                        Text(if (info.donorReason == DonorSetupReason.SHIZUKU_NOT_INSTALLED) "Скачать Shizuku" else "Открыть Shizuku")
                    }
                }
                DonorSetupReason.SHIZUKU_NEEDS_PERMISSION -> {
                    Button(onClick = { onRequestShizuku(); onDismiss() }) {
                        Text("Разрешить доступ")
                    }
                }
                DonorSetupReason.NO_DONOR_THEMES -> {
                    Button(onClick = { ThemeApply.openThemesApp(ctx); onDismiss() }) {
                        Text("Открыть «Темы»")
                    }
                }
                null -> if (info.canUninstallUpdates) {
                    Button(onClick = { ThemeApply.openThemeManagerInfo(ctx); onDismiss() }) {
                        Text("Открыть «Темы»")
                    }
                } else {
                    TextButton(onClick = { onDismiss(); onOpenCenter() }) {
                        Text("Центр защиты")
                    }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (info.donorReason != null) {
                    TextButton(onClick = { onDismiss(); onOpenCenter() }) {
                        Text("Центр защиты")
                    }
                }
                TextButton(onClick = onDismiss) { Text("Закрыть") }
            }
        }
    )
}

/** Итог подмены темы-донора на HyperOS 4: короткая инструкция на 1 нажатие и контроль Щита. */
@Composable
fun DonorPreparedDialog(
    info: ApplyResult.DonorPrepared,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val keeperRunning by ThemeKeeperService.running.collectAsState()
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        ThemeApply.setKeep(ctx, true)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Значки готовы к применению") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Значки записаны в тему-донора «${info.donorTitle}» (копия .mtz сохранена в Загрузки/${ThemeApply.FOLDER}).",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Что сделать в приложении «Темы»:\n" +
                            "1. Нажмите «Значки».\n" +
                            "2. Выберите «${info.donorTitle}».\n" +
                            "3. Нажмите «Применить».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (info.hasSystemModules) {
                    Text(
                        "Примечание: в режиме темы-донора на HyperOS 4 без root применяются значки рабочего стола; внутренние модули системных приложений защищены проверкой всей темы.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!keeperRunning) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Щит от сброса сейчас выключен — включите его, чтобы HyperOS не откатила значки через 8 часов.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            FilledTonalButton(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= 33 &&
                                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        ThemeApply.setKeep(ctx, true)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Включить Щит сейчас")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { ThemeApply.openCustomizeThemes(ctx); onDismiss() }) {
                Text("Открыть «Темы → Значки»")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Готово") }
        }
    )
}

/** Результат проверки: что показывает система сейчас и что в нашей теме. */
@Composable
fun DiagDialog(rows: List<DiagRow>, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Проверка значков", style = MaterialTheme.typography.titleLarge)
                        val ok = rows.count { it.ok == true }
                        Text(
                            "Применено: $ok из ${rows.size}. Слева — что показывает телефон, справа — значок из темы.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 72.dp)) {
                    items(rows) { r ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconBox(r.system?.let { { Image(bitmap = it, contentDescription = null, modifier = Modifier.size(40.dp)) } })
                            Text(" → ", style = MaterialTheme.typography.labelMedium)
                            IconBox(r.ours?.let { { Image(bitmap = it, contentDescription = null, modifier = Modifier.size(40.dp)) } })
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    (when (r.ok) { true -> "✓ "; false -> "✗ "; null -> "" }) + r.note + " · " + r.where,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (r.ok == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconBox(content: (@Composable () -> Unit)?) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) { content?.invoke() }
}
