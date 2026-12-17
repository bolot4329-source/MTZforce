package com.bluequark.mtzforge.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import com.bluequark.mtzforge.ThemeApply
import com.bluequark.mtzforge.ThemeKeeperService
import com.bluequark.mtzforge.ThemeManagerStatus
import java.io.File

private val ShieldGreen = Color(0xFF22C55E)
private val ShieldAmber = Color(0xFFF59E0B)
private val ShieldMuted = Color(0xFF94A3B8)

/** Центр применения темы, проверки «Тем» HyperOS и удержания темы от сброса. */
@Composable
fun ApplyDialog(
    lastPath: String?,
    themeStatus: ThemeManagerStatus?,
    onRefreshStatus: () -> Unit,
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
                                        status.directApplyAvailable -> ShieldGreen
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
                            status.isUpdatedSystemApp -> {
                                Text(
                                    "Обновление «Тем» закрыло прямой запуск .mtz. Откройте свойства «Тем» → «Удалить обновления», чтобы вернуть рабочую заводскую версию, и отключите автообновление в GetApps.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Button(
                                    onClick = { ThemeApply.openThemeManagerInfo(ctx) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Открыть «Темы» → Удалить обновления")
                                }
                                OutlinedButton(
                                    onClick = { ThemeApply.openGetApps(ctx) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Открыть GetApps (автообновление)")
                                }
                            }
                            else -> {
                                Text(
                                    "Во встроенной версии «Тем» (${status.versionName ?: "новой"}) закрыт прямой вход для сторонних .mtz. Готовый файл сохраняется в Загрузки/${ThemeApply.FOLDER}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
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

/** Понятное окно, когда системные «Темы» обновились и закрыли прямой запуск .mtz. */
@Composable
fun ThemeUpdateRequiredDialog(
    info: ApplyResult.ThemesUpdatedNoApi,
    lastPath: String?,
    onDismiss: () -> Unit,
    onOpenCenter: () -> Unit,
) {
    val ctx = LocalContext.current
    val fileName = lastPath?.let { File(it).name }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Обновились системные «Темы»") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    buildString {
                        append("Тема успешно собрана и сохранена в Загрузки/${ThemeApply.FOLDER}")
                        if (fileName != null) append(" ($fileName)")
                        append(".")
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    if (info.canUninstallUpdates) {
                        "Но в новой версии «Тем» (${info.versionName ?: "установленной"}) Xiaomi убрала прямой запуск сторонних .mtz.\n\n" +
                                "Как починить за 10 секунд:\n" +
                                "1. Нажмите кнопку ниже и выберите «Удалить обновления».\n" +
                                "2. Отключите автообновление «Тем» в GetApps.\n" +
                                "3. Вернитесь сюда и нажмите «Применить последнюю тему»."
                    } else {
                        "Во встроенной версии «Тем» (${info.versionName ?: "текущей"}) Xiaomi закрыла прямой импорт сторонних .mtz. " +
                                "Готовый файл уже сохранён в Загрузки/${ThemeApply.FOLDER}."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            if (info.canUninstallUpdates) {
                Button(onClick = { ThemeApply.openThemeManagerInfo(ctx); onDismiss() }) {
                    Text("Открыть «Темы»")
                }
            } else {
                TextButton(onClick = { onDismiss(); onOpenCenter() }) {
                    Text("Центр защиты")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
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
