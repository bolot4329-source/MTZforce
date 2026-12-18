package com.bluequark.mtzforge

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bluequark.mtzforge.core.IconColors
import com.bluequark.mtzforge.core.IconRecolor
import com.bluequark.mtzforge.core.MtzTheme
import com.bluequark.mtzforge.core.PsdReader
import com.bluequark.mtzforge.core.Raster
import com.bluequark.mtzforge.core.ThemeIcon
import com.bluequark.mtzforge.shizuku.DonorOpResult
import com.bluequark.mtzforge.shizuku.DonorTheme
import com.bluequark.mtzforge.shizuku.ShizukuDonorManager
import com.bluequark.mtzforge.shizuku.ShizukuState
import com.bluequark.mtzforge.shizuku.ShizukuStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class Origin(val title: String) {
    PSD("из PSD"), MTZ("из темы"), PNG("PNG"),
    SYSTEM("текущий значок приложения"), SHARE("пункт меню «Поделиться»")
}

enum class IconFilter(val title: String) {
    ALL("Все"),
    MODIFIED("Изменённые"),
    UNMATCHED("Без приложения"),
}

/** Один значок в редакторе. */
data class IconItem(
    val id: Long,
    val name: String,
    val pkg: String?,
    val autoMatched: Boolean,
    val origin: Origin,
    val basePkg: String?,          // для значков из темы-основы: исходный пакет
    val replaced: Boolean,         // картинку заменили на PNG
    val source: ByteArray,         // исходник (PNG, до 512 px)
    val thumb: Raster,             // миниатюра для сетки
    val colors: IconColors,                  // цвета значка: фон, логотип, дополнительные…
    val overrides: Map<Int, Int> = emptyMap(),  // номер цвета → новый цвет (только у этого значка)
    val component: String? = null,            // для пунктов «Поделиться»: пакет/экран
) {
    val modified: Boolean get() = overrides.isNotEmpty() || replaced || pkg != basePkg
}

/**
 * Итоговая замена цветов значка: своя правка значка важнее общей замены цвета темы.
 * Общая замена срабатывает, если цвет значка близок к заменяемому цвету темы.
 */
fun IconItem.colorMap(swaps: Map<Int, Int>): Map<Int, Int> {
    if (overrides.isEmpty() && swaps.isEmpty()) return emptyMap()
    val out = HashMap<Int, Int>()
    colors.palette.forEachIndexed { i, c ->
        val v = overrides[i] ?: IconRecolor.matchTheme(c, swaps.keys.toList())?.let { swaps[it] }
        if (v != null) out[i] = v
    }
    return out
}

/** Значок с применёнными цветами. */
fun IconItem.render(src: Raster, swaps: Map<Int, Int>): Raster = IconRecolor.recolor(src, colors, colorMap(swaps))

class AppInfo(val label: String, val pkg: String, val icon: ImageBitmap?)

data class UiState(
    val icons: List<IconItem> = emptyList(),
    val busy: String? = null,
    val progress: Float? = null,
    val message: String? = null,
    val psdName: String? = null,
    val baseTitle: String? = null,
    val psdMode: PsdReader.Mode = PsdReader.Mode.AUTO,
    val title: String = "Моя тема",
    val author: String = "",
    val outSize: Int = 432,
    val apps: List<AppInfo> = emptyList(),
    val swaps: Map<Int, Int> = emptyMap(),   // цвет темы → новый цвет (для всех значков сразу)
    val openItemId: Long? = null,            // открыть карточку этого значка
    val lastThemePath: String? = null,       // последняя тема, сохранённая в «Загрузки»
    val diag: List<DiagRow>? = null,         // результат проверки значков
    val searchQuery: String = "",
    val filter: IconFilter = IconFilter.ALL,
    val themeStatus: ThemeManagerStatus? = null,
    val themeUpdateAlert: ApplyResult.ThemesUpdatedNoApi? = null,
    val shizukuStatus: ShizukuStatus = ShizukuStatus(ShizukuState.NOT_INSTALLED),
    val donors: List<DonorTheme> = emptyList(),
    val selectedDonorId: String? = null,
    val donorsLoading: Boolean = false,
    val donorsError: String? = null,
    val donorPreparedAlert: ApplyResult.DonorPrepared? = null,
)

/** Строка проверки: что система показывает сейчас и что в нашей теме. */
class DiagRow(val title: String, val where: String, val system: ImageBitmap?, val ours: ImageBitmap?, val ok: Boolean?, val note: String)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        UiState(
            lastThemePath = ThemeApply.getLastThemePath(app),
            selectedDonorId = ShizukuDonorManager.getSelectedDonorId(app),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = 1L
    private var base: MtzTheme? = null
    private var basePkgs: Set<String> = emptySet()
    private var saveJob: Job? = null
    private var draftReady = false
    private val ctx get() = getApplication<Application>()

    init {
        ShizukuDonorManager.init(app)
        refreshThemeStatus()
        ThemeApply.ensureKeeper(app)
        viewModelScope.launch {
            ShizukuDonorManager.status.collect { st ->
                val prev = _state.value.shizukuStatus
                _state.update { it.copy(shizukuStatus = st) }
                if (st.isReady && (!prev.isReady || _state.value.donors.isEmpty())) {
                    refreshDonors()
                } else if (!st.isReady) {
                    _state.update { it.copy(donors = emptyList(), donorsError = null, donorsLoading = false) }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) { loadApps() }
        restoreDraft()
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }
    fun consumeOpenItem() = _state.update { it.copy(openItemId = null) }
    fun dismissThemeUpdateAlert() = _state.update { it.copy(themeUpdateAlert = null) }
    fun dismissDonorPreparedAlert() = _state.update { it.copy(donorPreparedAlert = null) }

    fun refreshThemeStatus() {
        val status = ThemeApply.inspectThemeManager(ctx)
        val shizuku = ShizukuDonorManager.refreshStatus(ctx)
        _state.update { it.copy(themeStatus = status, shizukuStatus = shizuku) }
        if (shizuku.isReady && !status.directApplyAvailable && _state.value.donors.isEmpty() && !_state.value.donorsLoading) {
            refreshDonors()
        }
    }

    fun requestShizukuPermission() {
        if (!ShizukuDonorManager.requestPermission()) {
            _state.update { it.copy(message = "Сначала запустите Shizuku через «Отладку по Wi-Fi»") }
        }
    }

    fun refreshDonors() {
        viewModelScope.launch {
            val st = ShizukuDonorManager.refreshStatus(ctx)
            if (!st.isReady) {
                _state.update { it.copy(shizukuStatus = st, donors = emptyList(), donorsLoading = false, donorsError = null) }
                return@launch
            }
            _state.update { it.copy(donorsLoading = true, donorsError = null) }
            val (list, err) = ShizukuDonorManager.listDonors(ctx)
            val saved = _state.value.selectedDonorId ?: ShizukuDonorManager.getSelectedDonorId(ctx)
            val picked = list.firstOrNull { it.localId == saved }?.localId ?: list.firstOrNull()?.localId
            if (picked != null && picked != saved) {
                ShizukuDonorManager.saveSelectedDonorId(ctx, picked)
            }
            _state.update {
                it.copy(
                    donors = list,
                    selectedDonorId = picked,
                    donorsLoading = false,
                    donorsError = err,
                )
            }
        }
    }

    fun selectDonor(localId: String) {
        ShizukuDonorManager.saveSelectedDonorId(ctx, localId)
        _state.update { it.copy(selectedDonorId = localId) }
    }

    fun restoreDonor(localId: String) = task("Восстанавливаю оригинал темы…") {
        val donor = _state.value.donors.firstOrNull { it.localId == localId }
        when (val res = ShizukuDonorManager.restoreDonorIcons(ctx, localId)) {
            is DonorOpResult.Ok -> {
                refreshDonors()
                _state.update {
                    it.copy(
                        message = "Оригинальные значки «${donor?.title ?: "донора"}» восстановлены. Примените их в «Темах»."
                    )
                }
            }
            is DonorOpResult.Error -> {
                _state.update { it.copy(message = "Не удалось восстановить: ${res.message}") }
            }
        }
    }

    fun setSearchQuery(q: String) = _state.update { it.copy(searchQuery = q) }
    fun setFilter(f: IconFilter) = _state.update { it.copy(filter = f) }

    private fun scheduleSaveDraft(force: Boolean = false) {
        if (force) draftReady = true
        if (!draftReady) return
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(500)
            try {
                val s = _state.value
                if (s.icons.isEmpty() && s.baseTitle == null && s.swaps.isEmpty()) {
                    ProjectStore.clearAll(ctx)
                } else {
                    ProjectStore.save(ctx, s, basePkgs)
                }
            } catch (_: Exception) { }
        }
    }

    private fun restoreDraft() {
        viewModelScope.launch(Dispatchers.Default) {
            val snap = try { ProjectStore.load(ctx) } catch (_: Exception) { null }
            if (snap == null) {
                draftReady = true
                return@launch
            }
            if (!snap.hasBaseMtz && snap.customIcons.isEmpty()) {
                _state.update {
                    it.copy(
                        title = snap.title,
                        author = snap.author,
                        outSize = snap.outSize,
                        psdMode = snap.psdMode,
                    )
                }
                draftReady = true
                return@launch
            }
            _state.update { it.copy(busy = "Восстанавливаю черновик…", progress = null) }
            try {
                val restored = mutableListOf<IconItem>()
                if (snap.hasBaseMtz) {
                    val file = ProjectStore.baseMtzFile(ctx)
                    val theme = MtzTheme.read(file)
                    base = theme
                    val bIcons = theme.appIcons()
                    basePkgs = bIcons.map { it.pkg }.toSet()
                    val overrideByBase = snap.mtzOverrides.associateBy { it.basePkg }
                    bIcons.forEachIndexed { idx, ti ->
                        if (ti.pkg in snap.removedBasePkgs) return@forEachIndexed
                        if (idx % 20 == 0) _state.update { it.copy(progress = idx.toFloat() / bIcons.size.coerceAtLeast(1)) }
                        val ov = overrideByBase[ti.pkg]
                        val bytes = ov?.replacedFile?.let { fn ->
                            val f = ProjectStore.iconFile(ctx, fn)
                            if (f.exists()) f.readBytes() else null
                        } ?: ti.png
                        try {
                            val item = makeItem(
                                name = ti.pkg,
                                raster = AndroidPng.decode(bytes),
                                origin = Origin.MTZ,
                                pkg = if (ov != null) ov.pkg else ti.pkg,
                                basePkg = ti.pkg,
                                auto = false
                            ).copy(
                                replaced = ov?.replacedFile != null,
                                overrides = ov?.overrides ?: emptyMap(),
                            )
                            restored += item
                        } catch (_: Exception) { }
                    }
                }
                for (ci in snap.customIcons) {
                    val f = ProjectStore.iconFile(ctx, ci.file)
                    if (!f.exists()) continue
                    try {
                        val item = makeItem(
                            name = ci.name,
                            raster = AndroidPng.decode(f.readBytes()),
                            origin = ci.origin,
                            pkg = ci.pkg,
                            basePkg = null,
                            auto = ci.autoMatched
                        ).copy(
                            overrides = ci.overrides,
                            component = ci.component,
                        )
                        restored += item
                    } catch (_: Exception) { }
                }
                _state.update { s ->
                    s.copy(
                        icons = restored,
                        title = snap.title,
                        author = snap.author,
                        outSize = snap.outSize,
                        psdName = snap.psdName,
                        baseTitle = snap.baseTitle,
                        psdMode = snap.psdMode,
                        swaps = snap.swaps,
                        message = if (restored.isNotEmpty()) "Восстановлен черновик (${restored.size} зн.)" else null
                    )
                }
            } catch (_: Exception) {
                ProjectStore.clearAll(ctx)
            } finally {
                _state.update { it.copy(busy = null, progress = null) }
                draftReady = true
            }
        }
    }

    /**
     * Взять текущий значок приложения (component == null) или экрана «Поделиться» (component задан)
     * и добавить в тему для правки. key — имя значка в теме: пакет или полное имя экрана.
     */
    fun addSystemIcon(key: String, title: String, component: ComponentName?) = task("Беру значок…") {
        _state.value.icons.firstOrNull { it.pkg == key }?.let { ex ->
            _state.update { it.copy(openItemId = ex.id) }
            return@task
        }
        val pm = ctx.packageManager
        val d = if (component != null) ShareIcons.resolve(pm, component)?.loadIcon(pm) ?: pm.getActivityIcon(component)
        else pm.getApplicationIcon(key)
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 512, 512)
        d.draw(Canvas(bmp))
        val r = bmp.toRaster()
        bmp.recycle()
        val item = makeItem(title, r, if (component != null) Origin.SHARE else Origin.SYSTEM, key, null, false)
            .copy(component = component?.flattenToString())
        _state.update {
            it.copy(
                icons = it.icons + item,
                openItemId = item.id,
                message = "Значок добавлен в тему: меняйте цвета, дорисуйте или замените на PNG"
            )
        }
        scheduleSaveDraft()
    }

    fun setPsdMode(m: PsdReader.Mode) {
        _state.update { it.copy(psdMode = m) }
        scheduleSaveDraft()
    }

    fun setTitle(t: String) {
        _state.update { it.copy(title = t) }
        scheduleSaveDraft()
    }

    fun setAuthor(a: String) {
        _state.update { it.copy(author = a) }
        scheduleSaveDraft()
    }

    fun setOutSize(s: Int) {
        _state.update { it.copy(outSize = s) }
        scheduleSaveDraft()
    }

    fun appLabel(pkg: String?): String? = pkg?.let { p -> _state.value.apps.firstOrNull { it.pkg == p }?.label }

    // ------------------------------------------------------------------ загрузка

    private fun displayName(uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val v = c.getString(0)
                    if (!v.isNullOrBlank()) return v
                }
            }
        } catch (_: Exception) { }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    private fun copyUriTo(uri: Uri, target: File): File {
        target.parentFile?.mkdirs()
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { input.copyTo(it, 1 shl 16) }
        } ?: throw IllegalStateException("Не удалось открыть файл")
        return target
    }

    private fun task(busy: String, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            _state.update { it.copy(busy = busy, progress = null) }
            try {
                block()
            } catch (e: OutOfMemoryError) {
                _state.update { it.copy(message = "Не хватило памяти. Попробуйте PSD поменьше или режим «По слоям»") }
            } catch (e: Exception) {
                _state.update { it.copy(message = "Ошибка: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _state.update { it.copy(busy = null, progress = null) }
            }
        }
    }

    private fun makeItem(name: String, raster: Raster, origin: Origin, pkg: String?, basePkg: String?, auto: Boolean): IconItem {
        var src = raster.toSquare()
        if (src.width > 512) src = src.scaleTo(512, 512)
        val colors = IconRecolor.analyze(src)
        return IconItem(
            id = nextId++, name = name, pkg = pkg, autoMatched = auto, origin = origin, basePkg = basePkg,
            replaced = false, source = AndroidPng.encode(src), thumb = src.scaleTo(128, 128), colors = colors,
        )
    }

    fun loadPsd(uri: Uri) = task("Читаю PSD…") {
        val name = displayName(uri)
        val file = copyUriTo(uri, File(ctx.cacheDir, "source.psd"))
        val newItems = mutableListOf<IconItem>()
        val res = try {
            PsdReader(file).read(
                mode = _state.value.psdMode,
                onProgress = { i, n ->
                    _state.update { it.copy(progress = if (n == 0) null else i.toFloat() / n, busy = "Вырезаю значки… $i из $n") }
                },
                onIcon = { ic ->
                    val (pkg, auto) = matchPackage(ic.name)
                    newItems += makeItem(ic.name, ic.raster, Origin.PSD, pkg, null, auto)
                }
            )
        } finally {
            file.delete()
        }
        val newPkgs = newItems.mapNotNull { it.pkg }.toSet()
        _state.update { s ->
            s.copy(
                icons = s.icons.filter { it.origin != Origin.PSD && (it.pkg == null || it.pkg !in newPkgs) } + newItems,
                psdName = name,
                message = buildString {
                    append("Найдено значков: ${newItems.size}")
                    val noPkg = newItems.count { it.pkg == null }
                    if (noPkg > 0) append(", без приложения: $noPkg")
                    append(if (res.usedComposite) " · как в Photoshop" else " · по слоям")
                    res.warnings.firstOrNull()?.let { append("\n").append(it) }
                }
            )
        }
        scheduleSaveDraft(force = true)
    }

    fun loadBaseMtz(uri: Uri) = task("Открываю тему…") {
        val name = displayName(uri)
        val file = copyUriTo(uri, ProjectStore.baseMtzFile(ctx))
        val theme = MtzTheme.read(file)
        base = theme
        val baseIcons = theme.appIcons()
        basePkgs = baseIcons.map { it.pkg }.toSet()
        val existing = _state.value.icons.filter { it.origin != Origin.MTZ }.mapNotNull { it.pkg }.toSet()
        val items = baseIcons.filter { it.pkg !in existing }.mapIndexedNotNull { i, ti ->
            if (i % 10 == 0) _state.update { it.copy(progress = i.toFloat() / baseIcons.size.coerceAtLeast(1)) }
            try { makeItem(ti.pkg, AndroidPng.decode(ti.png), Origin.MTZ, ti.pkg, ti.pkg, false) } catch (_: Exception) { null }
        }
        _state.update { s ->
            s.copy(
                icons = s.icons.filter { it.origin != Origin.MTZ } + items,
                baseTitle = theme.title ?: name,
                title = if (s.title == "Моя тема" && theme.title != null) theme.title + " (мод)" else s.title,
                message = "Тема-основа: ${theme.title ?: name} · значков в ней: ${baseIcons.size}"
            )
        }
        scheduleSaveDraft(force = true)
    }

    fun clearBase() {
        base = null
        basePkgs = emptySet()
        ProjectStore.clearBase(ctx)
        _state.update { s -> s.copy(baseTitle = null, icons = s.icons.filter { it.origin != Origin.MTZ }) }
        scheduleSaveDraft()
    }

    fun addPngs(uris: List<Uri>) = task("Добавляю картинки…") {
        val items = uris.mapNotNull { uri ->
            try {
                val n = displayName(uri).substringBeforeLast('.')
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@mapNotNull null
                val (pkg, auto) = matchPackage(n)
                makeItem(n, AndroidPng.decode(bytes), Origin.PNG, pkg, null, auto)
            } catch (_: Exception) { null }
        }
        val pkgs = items.mapNotNull { it.pkg }.toSet()
        _state.update { s ->
            s.copy(
                icons = s.icons.filter { it.pkg == null || it.pkg !in pkgs } + items,
                message = "Добавлено картинок: ${items.size}" + items.count { it.pkg == null }.let { if (it > 0) ", выберите для них приложение (значки с красной подписью)" else "" }
            )
        }
        scheduleSaveDraft(force = true)
    }

    fun replaceWithPng(id: Long, uri: Uri) = task("Заменяю значок…") {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@task
        var src = AndroidPng.decode(bytes).toSquare()
        if (src.width > 512) src = src.scaleTo(512, 512)
        val colors = IconRecolor.analyze(src)
        val png = AndroidPng.encode(src)
        val thumb = src.scaleTo(128, 128)
        updateItem(id) { it.copy(source = png, thumb = thumb, colors = colors, overrides = emptyMap(), replaced = true) }
    }

    // ------------------------------------------------------------------ правка

    private fun updateItem(id: Long, f: (IconItem) -> IconItem) {
        _state.update { s -> s.copy(icons = s.icons.map { if (it.id == id) f(it) else it }) }
        scheduleSaveDraft()
    }

    /** Цвет номер index у одного значка (0 — фон, 1 — логотип, дальше дополнительные). */
    fun setOverride(id: Long, index: Int, c: Int?) = updateItem(id) {
        it.copy(overrides = if (c == null) it.overrides - index else it.overrides + (index to c))
    }

    fun resetColors(id: Long) = updateItem(id) { it.copy(overrides = emptyMap()) }

    /** Цвет номер index у всех значков (например, фон всем). */
    fun setAllIndex(index: Int, c: Int?) {
        _state.update { s ->
            s.copy(icons = s.icons.map { if (index >= it.colors.palette.size) it else it.copy(overrides = if (c == null) it.overrides - index else it.overrides + (index to c)) })
        }
        scheduleSaveDraft()
    }

    /** Заменить цвет темы во всех значках, где он встречается. */
    fun setSwap(source: Int, c: Int?) {
        _state.update { s ->
            val cleaned = s.swaps.filterKeys { IconRecolor.dist(it, source) > IconRecolor.THEME_MATCH }
            s.copy(swaps = if (c == null) cleaned else cleaned + (source to c))
        }
        scheduleSaveDraft()
    }

    /** Пара «основной + дополнительный». */
    fun applyPair(main: Int, accent: Int) {
        _state.update { s ->
            val theme = IconRecolor.themePalette(s.icons.map { it.colors })
            var sw = s.swaps
            fun put(src: Int, c: Int) { sw = sw.filterKeys { IconRecolor.dist(it, src) > IconRecolor.THEME_MATCH } + (src to c) }
            theme.main?.let { put(it, main) }
            theme.accent?.let { put(it, accent) }
            s.copy(swaps = sw, message = if (theme.accent == null) "Дополнительный цвет в значках не найден — изменён только основной" else null)
        }
        scheduleSaveDraft()
    }

    fun resetAllColors() {
        _state.update { s -> s.copy(swaps = emptyMap(), icons = s.icons.map { it.copy(overrides = emptyMap()) }) }
        scheduleSaveDraft()
    }

    /** Значок в полном размере с текущими цветами — для редактора рисования. */
    fun fullRender(id: Long): Raster? {
        val s = _state.value
        val item = s.icons.firstOrNull { it.id == id } ?: return null
        return item.render(AndroidPng.decode(item.source), s.swaps)
    }

    /** Результат рисования становится новым исходником значка (цвета «впекаются»). */
    fun applyPaint(id: Long, r: Raster) = task("Сохраняю значок…") {
        val colors = IconRecolor.analyze(r)
        val png = AndroidPng.encode(r)
        val thumb = r.scaleTo(128, 128)
        updateItem(id) { it.copy(source = png, thumb = thumb, colors = colors, overrides = emptyMap(), replaced = true) }
    }

    fun setPackage(id: Long, pkg: String) {
        val p = pkg.trim()
        if (p.isEmpty()) return
        _state.update { s ->
            val others = s.icons.filter { it.id != id && it.pkg == p }
            s.copy(
                icons = s.icons.filter { o -> others.none { it.id == o.id } }.map { if (it.id == id) it.copy(pkg = p, autoMatched = false) else it },
                message = if (others.isNotEmpty()) "Прежний значок для $p убран" else null
            )
        }
        scheduleSaveDraft()
    }

    fun remove(id: Long) {
        _state.update { s -> s.copy(icons = s.icons.filter { it.id != id }) }
        scheduleSaveDraft()
    }

    fun clearAll() {
        base = null
        basePkgs = emptySet()
        saveJob?.cancel()
        ProjectStore.clearAll(ctx)
        _state.update { s ->
            s.copy(
                icons = emptyList(),
                psdName = null,
                baseTitle = null,
                swaps = emptyMap(),
                searchQuery = "",
                filter = IconFilter.ALL,
            )
        }
    }

    // ------------------------------------------------------------------ экспорт

    private class Built(val icons: Int, val modules: Int, val fromBase: Int, val skipped: Int, val notes: List<String>)

    /** Собирает тему в поток. Вызывается из export() и exportAndApply(). */
    private fun buildTheme(out: java.io.OutputStream, sys: SysViewModel): Built {
        val s = _state.value
        val theme = base
        val size = s.outSize
        val pm = ctx.packageManager
        val withPkg = s.icons.filter { it.pkg != null }.reversed().distinctBy { it.pkg }.reversed()
        val toWrite = withPkg.filter { theme == null || it.origin != Origin.MTZ || it.modified || it.colorMap(s.swaps).isNotEmpty() }
        val explicitKeys = withPkg.mapNotNull { it.pkg }.toSet()
        val icons = mutableListOf<ThemeIcon>()
        val shareModules = mutableListOf<com.bluequark.mtzforge.core.ModuleIcon>()
        val notes = mutableListOf<String>()
        toWrite.forEachIndexed { i, item ->
            _state.update { st -> st.copy(progress = i.toFloat() / toWrite.size.coerceAtLeast(1), busy = "Собираю MTZ… $i из ${toWrite.size}") }
            val full = item.render(AndroidPng.decode(item.source), s.swaps)
            val png = AndroidPng.encode(full.scaleTo(size, size))
            val key = item.pkg!!
            val owner = ownerOf(key)
            icons += ThemeIcon(key, png, owner)
            if (owner == null && '#' !in key) {
                for (k in ShareIcons.launcherKeys(pm, key)) if (k != key && k !in explicitKeys) icons += ThemeIcon(k, png, key)
            }
            val cn = item.component?.let { android.content.ComponentName.unflattenFromString(it) }
            if (cn != null) {
                val info = ShareIcons.classify(ctx, cn)
                shareModules += ShareIcons.moduleWrites(info, cn.packageName, full)
                if (info.kind == ShareKind.VECTOR) notes += "«${item.name}»: векторный значок, HyperOS может его не заменить"
            }
        }
        val bPkgs = theme?.appIcons()?.map { it.pkg }?.toSet() ?: emptySet()
        val removed = bPkgs - explicitKeys - icons.map { it.pkg }.toSet()
        val preview = if (withPkg.isEmpty()) null else AndroidPng.encode(Raster.grid(
            withPkg.take(24).map { it.render(it.thumb, s.swaps) },
            cols = 4, cell = 128, gap = 22, background = 0xFF0E1116.toInt()
        ))
        _state.update { it.copy(progress = null) }
        val modules = sys.buildModules { msg -> _state.update { st -> st.copy(busy = msg) } } + shareModules
        _state.update { it.copy(busy = "Записываю файл…") }
        MtzTheme.write(out, theme, icons, removed, s.title, s.author, preview, modules)
        return Built(toWrite.size, modules.size, withPkg.size - toWrite.size, s.icons.count { it.pkg == null }, notes)
    }

    private fun summary(b: Built, prefix: String): String =
        prefix + " Значков: ${b.icons}" +
                (if (b.modules > 0) ", внутри приложений: ${b.modules}" else "") +
                (if (base != null) " (+ ${b.fromBase} из основы)" else "") +
                (if (b.skipped > 0) "\nПропущено без приложения: ${b.skipped}" else "") +
                b.notes.take(3).joinToString("") { "\n$it" }

    fun export(uri: Uri, sys: SysViewModel) = task("Собираю MTZ…") {
        val b = ctx.contentResolver.openOutputStream(uri)?.use { out -> buildTheme(out, sys) }
            ?: throw IllegalStateException("Не удалось сохранить файл")
        _state.update { it.copy(message = summary(b, "Готово!")) }
    }

    /** Собрать, положить в «Загрузки/MTZ Forge» и сразу применить (напрямую или через Shizuku-донора на HyperOS 4). */
    fun exportAndApply(sys: SysViewModel) = task("Собираю MTZ…") {
        var built: Built? = null
        val path = ThemeApply.saveToDownloads(ctx, _state.value.title) { out -> built = buildTheme(out, sys) }
        val b = built
        val baseMsg = if (b != null) summary(b, "Сохранено в Загрузки/${ThemeApply.FOLDER}.") else "Тема сохранена."
        applySavedTheme(path, baseMsg, hasSystemModules = (b?.modules ?: 0) > 0)
    }

    fun reapplyLast() {
        val p = _state.value.lastThemePath ?: return
        task("Применяю последнюю тему…") {
            applySavedTheme(p, baseMsg = null, hasSystemModules = false)
        }
    }

    private suspend fun applySavedTheme(path: String, baseMsg: String?, hasSystemModules: Boolean) {
        val status = ThemeApply.inspectThemeManager(ctx)
        val shizuku = ShizukuDonorManager.refreshStatus(ctx)
        if (!status.installed) {
            _state.update {
                it.copy(
                    lastThemePath = path,
                    themeStatus = status,
                    shizukuStatus = shizuku,
                    message = listOfNotNull(baseMsg, "На телефоне не найдено системное приложение Xiaomi «Темы».").joinToString("\n")
                )
            }
            return
        }
        if (status.directApplyAvailable) {
            when (val result = ThemeApply.apply(ctx, path)) {
                ApplyResult.Opened -> {
                    _state.update {
                        it.copy(
                            lastThemePath = path,
                            themeStatus = status,
                            shizukuStatus = shizuku,
                            message = listOfNotNull(baseMsg, "Открываю «Темы» — подтвердите применение.").joinToString("\n")
                        )
                    }
                }
                is ApplyResult.ThemesUpdatedNoApi -> {
                    _state.update {
                        it.copy(
                            lastThemePath = path,
                            themeStatus = status,
                            shizukuStatus = shizuku,
                            themeUpdateAlert = result,
                            message = baseMsg
                        )
                    }
                }
                is ApplyResult.Failed -> {
                    _state.update {
                        it.copy(
                            lastThemePath = path,
                            themeStatus = status,
                            shizukuStatus = shizuku,
                            message = listOfNotNull(baseMsg, "Не удалось открыть «Темы»: ${result.reason}").joinToString("\n")
                        )
                    }
                }
                else -> { }
            }
            return
        }

        // ---- Режим HyperOS 4 (нет ApplyThemeForScreenshot): применяем через Shizuku и тему-донора.
        if (!shizuku.isReady) {
            val reason = when (shizuku.state) {
                ShizukuState.NOT_INSTALLED -> DonorSetupReason.SHIZUKU_NOT_INSTALLED
                ShizukuState.NOT_RUNNING -> DonorSetupReason.SHIZUKU_NOT_RUNNING
                ShizukuState.NEEDS_PERMISSION -> DonorSetupReason.SHIZUKU_NEEDS_PERMISSION
                ShizukuState.READY -> DonorSetupReason.NO_DONOR_THEMES
            }
            _state.update {
                it.copy(
                    lastThemePath = path,
                    themeStatus = status,
                    shizukuStatus = shizuku,
                    themeUpdateAlert = ApplyResult.ThemesUpdatedNoApi(status.versionName, status.isUpdatedSystemApp, reason),
                    message = baseMsg
                )
            }
            return
        }

        var donors = _state.value.donors
        if (donors.isEmpty()) {
            _state.update { it.copy(busy = "Ищу тему-донора в «Темах»…") }
            val (loaded, err) = ShizukuDonorManager.listDonors(ctx)
            donors = loaded
            val saved = _state.value.selectedDonorId ?: ShizukuDonorManager.getSelectedDonorId(ctx)
            val picked = donors.firstOrNull { it.localId == saved }?.localId ?: donors.firstOrNull()?.localId
            if (picked != null) ShizukuDonorManager.saveSelectedDonorId(ctx, picked)
            _state.update { it.copy(donors = donors, selectedDonorId = picked, donorsError = err) }
        }

        val donor = donors.firstOrNull { it.localId == _state.value.selectedDonorId } ?: donors.firstOrNull()
        if (donor == null) {
            _state.update {
                it.copy(
                    lastThemePath = path,
                    themeStatus = status,
                    shizukuStatus = shizuku,
                    themeUpdateAlert = ApplyResult.ThemesUpdatedNoApi(
                        status.versionName,
                        status.isUpdatedSystemApp,
                        DonorSetupReason.NO_DONOR_THEMES
                    ),
                    message = baseMsg
                )
            }
            return
        }

        _state.update { it.copy(busy = "Записываю значки в «${donor.title}»…") }
        when (val op = ShizukuDonorManager.applyIconsToDonor(ctx, donor.localId, path)) {
            is DonorOpResult.Ok -> {
                val opened = ThemeApply.openCustomizeThemes(ctx)
                refreshDonors()
                _state.update {
                    it.copy(
                        lastThemePath = path,
                        themeStatus = status,
                        shizukuStatus = shizuku,
                        donorPreparedAlert = ApplyResult.DonorPrepared(donor.title, opened, hasSystemModules),
                        message = baseMsg
                    )
                }
            }
            is DonorOpResult.Error -> {
                _state.update {
                    it.copy(
                        lastThemePath = path,
                        themeStatus = status,
                        shizukuStatus = shizuku,
                        message = listOfNotNull(baseMsg, "Ошибка Shizuku: ${op.message}").joinToString("\n")
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ проверка значков

    /** Что система показывает сейчас для наших значков (тема Xiaomi подставляется и в нашем процессе). */
    fun diagnose() = task("Проверяю значки…") {
        val s = _state.value
        val pm = ctx.packageManager
        val rows = mutableListOf<DiagRow>()
        val list = s.icons.filter { it.pkg != null }.take(150)
        list.forEachIndexed { i, item ->
            _state.update { st -> st.copy(progress = i.toFloat() / list.size.coerceAtLeast(1)) }
            val key = item.pkg!!
            val cn = item.component?.let { android.content.ComponentName.unflattenFromString(it) }
            val kind = cn?.let { ShareIcons.classify(ctx, it).kind }
            val full = item.render(item.thumb, s.swaps).scaleTo(64, 64)
            val ours = if (kind == ShareKind.ADAPTIVE) Raster(64, 64).also { it.drawOver(full.scaleTo(43, 43), 10, 10) } else full
            var where = "—"
            val d = try {
                if (cn != null) {
                    where = "меню «Поделиться»"
                    ShareIcons.resolve(pm, cn)?.loadIcon(pm)
                } else {
                    where = "рабочий стол"
                    val owner = ownerOf(key)
                    val comp = when {
                        '#' in key -> android.content.ComponentName(key.substringBefore('#'), key.substringAfter('#'))
                        owner != null -> android.content.ComponentName(owner, key)
                        else -> pm.getLaunchIntentForPackage(key)?.component
                    }
                    if (comp != null) pm.getActivityIcon(comp) else pm.getApplicationIcon(key)
                }
            } catch (_: Exception) { null }
            val sys = d?.let {
                val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                it.setBounds(0, 0, 64, 64); it.draw(Canvas(bmp))
                bmp.toRaster().also { bmp.recycle() }
            }
            val diff = sys?.let { iconDiff(it, ours) }
            val ok = diff?.let { it < 45.0 }
            val note = when {
                sys == null -> "приложение не найдено на телефоне"
                ok == true -> "значок из темы применён"
                kind == ShareKind.VECTOR -> "векторный значок — тема его не меняет"
                else -> "показан другой значок"
            }
            rows += DiagRow(item.name, where, sys?.toBitmap()?.asImageBitmap(), ours.toBitmap().asImageBitmap(), ok, note)
        }
        _state.update { it.copy(diag = rows.sortedBy { r -> r.ok == true }, progress = null) }
    }

    fun closeDiag() = _state.update { it.copy(diag = null) }

    /** Средняя разница цвета в центре двух значков 64×64 (0 — одинаковые). */
    private fun iconDiff(a: Raster, b: Raster): Double {
        var sum = 0.0; var n = 0
        for (i in a.pixels.indices) {
            val x = i % 64; val y = i / 64
            if (x < 14 || x >= 50 || y < 14 || y >= 50) continue
            val p = a.pixels[i]; val q = b.pixels[i]
            val pa = p ushr 24; val qa = q ushr 24
            if (pa < 128 && qa < 128) continue
            n++
            if ((pa < 128) != (qa < 128)) { sum += 255.0; continue }
            sum += (kotlin.math.abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)) +
                    kotlin.math.abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)) +
                    kotlin.math.abs((p and 0xFF) - (q and 0xFF))) / 3.0
        }
        return if (n == 0) 255.0 else sum / n
    }

    // ------------------------------------------------------------------ приложения

    private fun ownerOf(key: String): String? {
        if ('#' in key) return key.substringBefore('#')
        if (key.substringAfterLast('.').firstOrNull()?.isUpperCase() != true) return null
        val pm = ctx.packageManager
        fun installed(p: String) = try { pm.getPackageInfo(p, 0); true } catch (_: Exception) { false }
        if (installed(key)) return null
        var k = key
        while ('.' in k) {
            k = k.substringBeforeLast('.')
            if (k.count { it == '.' } < 1) break
            if (installed(k)) return k
        }
        return null
    }

    private fun loadApps() {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        } catch (_: Exception) { emptyList() }
        val multi = list.groupBy { it.activityInfo.packageName }.filterValues { it.size > 1 }.keys
        val perActivity = list.distinctBy { it.activityInfo.packageName + "/" + it.activityInfo.name }.map { ri ->
            val pkg = if (ri.activityInfo.packageName in multi) IconRecolor.themeIconName(ri.activityInfo.packageName, ri.activityInfo.name)
            else ri.activityInfo.packageName
            val label = try { ri.loadLabel(pm).toString() } catch (_: Exception) { pkg }
            val icon = try {
                val d = ri.loadIcon(pm)
                val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                d.setBounds(0, 0, 96, 96)
                d.draw(c)
                bmp.asImageBitmap()
            } catch (_: Exception) { null }
            AppInfo(label, pkg, icon)
        }
        val packageLevel = multi.mapNotNull { p ->
            try {
                val ai = pm.getApplicationInfo(p, 0)
                AppInfo(ai.loadLabel(pm).toString() + " (общий значок)", p, perActivity.firstOrNull { it.pkg.startsWith(p) }?.icon)
            } catch (_: Exception) { null }
        }
        val apps = (perActivity + packageLevel).sortedBy { it.label.lowercase() }
        _state.update { s ->
            val fixed = s.icons.map { ic ->
                if (ic.pkg != null) ic else {
                    val (p, auto) = matchPackage(ic.name, apps)
                    if (p != null) ic.copy(pkg = p, autoMatched = auto) else ic
                }
            }
            s.copy(apps = apps, icons = fixed)
        }
    }

    private val pkgRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    private fun norm(s: String): String =
        s.lowercase()
            .replace(Regex("^(blue|ic|icon|app|oled)[_\\- ]+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

    /** Подбор пакета по имени слоя/файла: «com.android.chrome», «Telegram», «blue_youtube»… */
    private fun matchPackage(rawName: String, apps: List<AppInfo> = _state.value.apps): Pair<String?, Boolean> {
        val name = rawName.trim().removeSuffix(".png").removeSuffix(".PNG")
        if (pkgRegex.matches(name)) return name to false
        val n = norm(name)
        if (n.length < 3) return null to false
        apps.firstOrNull { norm(it.label) == n }?.let { return it.pkg to true }
        apps.firstOrNull { a -> a.pkg.lowercase().split('.').any { it == n } }?.let { return it.pkg to true }
        if (n.length >= 4) {
            apps.firstOrNull { a -> val l = norm(a.label); l.length >= 4 && (l.startsWith(n) || n.startsWith(l)) }
                ?.let { return it.pkg to true }
        }
        return null to false
    }
}
