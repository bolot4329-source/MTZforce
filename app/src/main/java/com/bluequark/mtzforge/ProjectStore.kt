package com.bluequark.mtzforge

import android.content.Context
import com.bluequark.mtzforge.core.PsdReader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Запись об изменённом значке из темы-основы MTZ. */
data class SavedMtzOverride(
    val basePkg: String,
    val pkg: String?,
    val overrides: Map<Int, Int>,
    val replacedFile: String?,
)

/** Запись о пользовательском значке (PSD, PNG, системный или пункт «Поделиться»). */
data class SavedCustomIcon(
    val name: String,
    val pkg: String?,
    val autoMatched: Boolean,
    val origin: Origin,
    val overrides: Map<Int, Int>,
    val component: String?,
    val file: String,
)

/** Снимок черновика темы на диске. */
data class DraftSnapshot(
    val title: String,
    val author: String,
    val outSize: Int,
    val psdName: String?,
    val baseTitle: String?,
    val psdMode: PsdReader.Mode,
    val swaps: Map<Int, Int>,
    val hasBaseMtz: Boolean,
    val removedBasePkgs: Set<String>,
    val mtzOverrides: List<SavedMtzOverride>,
    val customIcons: List<SavedCustomIcon>,
)

/**
 * Лёгкое локальное сохранение черновика в filesDir/draft/.
 * Не дублирует сотни нетронутых PNG из темы-основы: хранит саму base.mtz,
 * state.json с цветами/настройками и PNG только добавленных или заменённых значков.
 */
object ProjectStore {

    private fun draftDir(ctx: Context): File = File(ctx.filesDir, "draft").apply { mkdirs() }
    private fun iconsDir(ctx: Context): File = File(draftDir(ctx), "icons").apply { mkdirs() }
    private fun stateFile(ctx: Context): File = File(draftDir(ctx), "state.json")

    fun baseMtzFile(ctx: Context): File = File(draftDir(ctx), "base.mtz")

    fun iconFile(ctx: Context, name: String): File = File(iconsDir(ctx), name)

    fun save(ctx: Context, state: UiState, basePkgs: Set<String>) {
        val dir = draftDir(ctx)
        val iDir = iconsDir(ctx)
        val usedFiles = HashSet<String>()

        val currentBasePkgs = state.icons.mapNotNull { it.basePkg }.toSet()
        val removedBase = if (state.baseTitle != null) (basePkgs - currentBasePkgs) else emptySet()

        val mtzOverridesArr = JSONArray()
        val customArr = JSONArray()

        for (item in state.icons) {
            if (item.origin == Origin.MTZ && item.basePkg != null) {
                if (!item.modified) continue
                val repFile = if (item.replaced) {
                    val fn = "mtz_${item.basePkg.hashCode().toUInt()}_${item.source.contentHashCode().toUInt()}.png"
                    writeBytesIfMissing(File(iDir, fn), item.source)
                    usedFiles += fn
                    fn
                } else null
                mtzOverridesArr.put(JSONObject().apply {
                    put("basePkg", item.basePkg)
                    if (item.pkg != null) put("pkg", item.pkg)
                    put("overrides", intMapToJson(item.overrides))
                    if (repFile != null) put("replacedFile", repFile)
                })
            } else {
                val fn = "custom_${item.id}_${item.source.contentHashCode().toUInt()}.png"
                writeBytesIfMissing(File(iDir, fn), item.source)
                usedFiles += fn
                customArr.put(JSONObject().apply {
                    put("name", item.name)
                    if (item.pkg != null) put("pkg", item.pkg)
                    put("autoMatched", item.autoMatched)
                    put("origin", item.origin.name)
                    put("overrides", intMapToJson(item.overrides))
                    if (item.component != null) put("component", item.component)
                    put("file", fn)
                })
            }
        }

        val root = JSONObject().apply {
            put("v", 1)
            put("title", state.title)
            put("author", state.author)
            put("outSize", state.outSize)
            if (state.psdName != null) put("psdName", state.psdName)
            if (state.baseTitle != null) put("baseTitle", state.baseTitle)
            put("psdMode", state.psdMode.name)
            put("swaps", intMapToJson(state.swaps))
            put("hasBaseMtz", state.baseTitle != null && baseMtzFile(ctx).exists())
            put("removedBasePkgs", JSONArray(removedBase.toList()))
            put("mtzOverrides", mtzOverridesArr)
            put("customIcons", customArr)
        }

        val tmp = File(dir, "state.json.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(stateFile(ctx))) {
            stateFile(ctx).writeText(root.toString(), Charsets.UTF_8)
            tmp.delete()
        }

        // подчищаем старые PNG, которых уже нет в черновике
        iDir.listFiles()?.forEach { f ->
            if (f.name !in usedFiles) f.delete()
        }
    }

    fun load(ctx: Context): DraftSnapshot? {
        val f = stateFile(ctx)
        if (!f.exists()) return null
        return try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val mode = try {
                PsdReader.Mode.valueOf(root.optString("psdMode", PsdReader.Mode.AUTO.name))
            } catch (_: Exception) {
                PsdReader.Mode.AUTO
            }
            val removed = HashSet<String>()
            root.optJSONArray("removedBasePkgs")?.let { arr ->
                for (i in 0 until arr.length()) removed += arr.optString(i)
            }
            val mtzOverrides = mutableListOf<SavedMtzOverride>()
            root.optJSONArray("mtzOverrides")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val bp = o.optString("basePkg").takeIf { it.isNotBlank() } ?: continue
                    mtzOverrides += SavedMtzOverride(
                        basePkg = bp,
                        pkg = o.optString("pkg").takeIf { it.isNotBlank() },
                        overrides = jsonToIntMap(o.optJSONObject("overrides")),
                        replacedFile = o.optString("replacedFile").takeIf { it.isNotBlank() },
                    )
                }
            }
            val customIcons = mutableListOf<SavedCustomIcon>()
            root.optJSONArray("customIcons")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val file = o.optString("file").takeIf { it.isNotBlank() } ?: continue
                    val origin = try {
                        Origin.valueOf(o.optString("origin", Origin.PNG.name))
                    } catch (_: Exception) {
                        Origin.PNG
                    }
                    customIcons += SavedCustomIcon(
                        name = o.optString("name", "icon"),
                        pkg = o.optString("pkg").takeIf { it.isNotBlank() },
                        autoMatched = o.optBoolean("autoMatched", false),
                        origin = origin,
                        overrides = jsonToIntMap(o.optJSONObject("overrides")),
                        component = o.optString("component").takeIf { it.isNotBlank() },
                        file = file,
                    )
                }
            }
            DraftSnapshot(
                title = root.optString("title", "Моя тема"),
                author = root.optString("author", ""),
                outSize = root.optInt("outSize", 432).takeIf { it in listOf(192, 432, 512) } ?: 432,
                psdName = root.optString("psdName").takeIf { it.isNotBlank() },
                baseTitle = root.optString("baseTitle").takeIf { it.isNotBlank() },
                psdMode = mode,
                swaps = jsonToIntMap(root.optJSONObject("swaps")),
                hasBaseMtz = root.optBoolean("hasBaseMtz", false) && baseMtzFile(ctx).exists(),
                removedBasePkgs = removed,
                mtzOverrides = mtzOverrides,
                customIcons = customIcons,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun clearBase(ctx: Context) {
        try { baseMtzFile(ctx).delete() } catch (_: Exception) { }
    }

    fun clearAll(ctx: Context) {
        try { draftDir(ctx).deleteRecursively() } catch (_: Exception) { }
    }

    private fun writeBytesIfMissing(file: File, bytes: ByteArray) {
        if (!file.exists() || file.length() != bytes.size.toLong()) {
            file.writeBytes(bytes)
        }
    }

    private fun intMapToJson(map: Map<Int, Int>): JSONObject = JSONObject().apply {
        for ((k, v) in map) put(k.toString(), v)
    }

    private fun jsonToIntMap(obj: JSONObject?): Map<Int, Int> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<Int, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val ki = k.toIntOrNull() ?: continue
            out[ki] = obj.optInt(k)
        }
        return out
    }
}
