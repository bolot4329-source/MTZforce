package com.bluequark.mtzforge.shizuku

import android.content.Context
import androidx.annotation.Keep
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.system.exitProcess

/**
 * Привилегированный сервис Shizuku (работает с UID 2000 / группой ext_data_rw или root).
 * Читает официальные темы-доноры в Android/data/com.android.thememanager/files/MIUI/theme/.data
 * и безопасно подменяет content/icons/<localId>.mrc через unlink + copy, не трогая .mrm и .mra.
 */
@Keep
class ThemeDonorService : IThemeDonorService.Stub {

    @Keep
    constructor() : super()

    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    override fun listDonors(backupDirPath: String?): String {
        return try {
            val base = resolveThemeDataDir()
                ?: return DonorMetaParser.encodeDonorsResponse(
                    emptyList(),
                    "Папка «Тем» HyperOS не найдена (откройте приложение «Темы» и скачайте любую бесплатную тему)"
                )
            val metaIconsDir = File(base, "meta/icons")
            val contentIconsDir = File(base, "content/icons")
            val rightsThemeDir = File(base, "rights/theme")
            if (!metaIconsDir.isDirectory) {
                return DonorMetaParser.encodeDonorsResponse(emptyList(), null)
            }
            val files = metaIconsDir.listFiles { f -> f.isFile && f.name.endsWith(".mrm") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
            val backupDir = backupDirPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            val result = ArrayList<DonorTheme>()
            for (mrmFile in files) {
                val meta = try {
                    DonorMetaParser.parseMrm(mrmFile.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    null
                } ?: continue
                val mrcFile = File(contentIconsDir, "${meta.localId}.mrc")
                val mraFile = File(rightsThemeDir, "${meta.productId}.mra")
                if (!mrcFile.isFile || !mraFile.isFile) continue
                val currentHash = try { sha1File(mrcFile) } catch (_: Exception) { "" }
                val patched = meta.originalHash.isNotEmpty() &&
                        currentHash.isNotEmpty() &&
                        !currentHash.equals(meta.originalHash, ignoreCase = true)
                val hasBackup = backupDir != null && File(backupDir, "${meta.localId}.mrc").isFile
                result += DonorTheme(
                    localId = meta.localId,
                    productId = meta.productId,
                    title = meta.title,
                    author = meta.author,
                    originalHash = meta.originalHash,
                    currentHash = currentHash,
                    currentSize = mrcFile.length(),
                    platform = meta.platform,
                    patched = patched,
                    hasBackup = hasBackup,
                )
            }
            DonorMetaParser.encodeDonorsResponse(result, null)
        } catch (e: Exception) {
            DonorMetaParser.encodeDonorsResponse(emptyList(), e.message ?: e.javaClass.simpleName)
        }
    }

    override fun applyIconsToDonor(localId: String?, sourceMtzPath: String?, backupDirPath: String?): String {
        if (!DonorMetaParser.isSafeId(localId)) return "ERR:Некорректный идентификатор темы-донора"
        if (sourceMtzPath.isNullOrBlank()) return "ERR:Не указан путь к файлу .mtz"
        val id = localId!!
        val mtzFile = File(sourceMtzPath)
        if (!mtzFile.isFile || mtzFile.length() == 0L) {
            return "ERR:Файл .mtz не найден или пуст ($sourceMtzPath)"
        }
        val base = resolveThemeDataDir() ?: return "ERR:Папка данных «Тем» недоступна"
        val mrmFile = File(base, "meta/icons/$id.mrm")
        val contentDir = File(base, "content/icons")
        val targetMrc = File(contentDir, "$id.mrc")
        if (!mrmFile.isFile || !contentDir.isDirectory) {
            return "ERR:Выбранная тема-донор больше не найдена в «Темах»"
        }
        val meta = try {
            DonorMetaParser.parseMrm(mrmFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        } ?: return "ERR:Не удалось прочитать метаданные темы-донора"
        val mraFile = File(base, "rights/theme/${meta.productId}.mra")
        if (!mraFile.isFile) {
            return "ERR:У выбранной темы нет официальной подписи Xiaomi (.mra)"
        }

        // Если оригинал донора ещё не сохранён в резервную копию и файл не тронут — сохраняем его.
        if (!backupDirPath.isNullOrBlank() && targetMrc.isFile) {
            try {
                val backupDir = File(backupDirPath)
                if (!backupDir.exists()) backupDir.mkdirs()
                val backupFile = File(backupDir, "$id.mrc")
                if (!backupFile.isFile) {
                    val curHash = sha1File(targetMrc)
                    if (meta.originalHash.isEmpty() || curHash.equals(meta.originalHash, ignoreCase = true)) {
                        val bTmp = File(backupDir, "$id.mrc.tmp")
                        try {
                            copyFile(targetMrc, bTmp)
                            if (!bTmp.renameTo(backupFile)) {
                                copyFile(bTmp, backupFile)
                                bTmp.delete()
                            }
                        } catch (_: Exception) {
                            bTmp.delete()
                        }
                    }
                }
            } catch (_: Exception) {
                // Резервная копия оригинала донора необязательна — не блокируем установку.
            }
        }

        val tmpMrc = File(contentDir, "$id.mrc.mtzforge.tmp")
        return try {
            val (written, sha1) = ZipFile(mtzFile).use { zip ->
                val iconsEntry = zip.getEntry("icons")
                    ?: return "ERR:В файле .mtz отсутствует архив значков (icons)"
                val md = MessageDigest.getInstance("SHA-1")
                var total = 0L
                zip.getInputStream(iconsEntry).use { input ->
                    FileOutputStream(tmpMrc).use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            md.update(buf, 0, n)
                            out.write(buf, 0, n)
                            total += n
                        }
                        out.flush()
                    }
                }
                total to md.digest().toHex()
            }
            if (written <= 0L) {
                return "ERR:Архив значков внутри .mtz пустой"
            }
            // Важно для HyperOS 4: исходный .mrc принадлежит system_theme:system_theme,
            // поэтому перезапись поверх даёт Permission denied, но unlink + create в папке ext_data_rw работает.
            if (targetMrc.exists() && !targetMrc.delete()) {
                return "ERR:Не удалось удалить старый файл значков донора (нет прав записи в content/icons)"
            }
            if (!tmpMrc.renameTo(targetMrc)) {
                copyFile(tmpMrc, targetMrc)
                tmpMrc.delete()
            }
            if (!targetMrc.isFile || targetMrc.length() != written) {
                return "ERR:Проверка после записи не прошла"
            }
            "OK:$written:$sha1"
        } catch (e: Exception) {
            "ERR:${e.message ?: e.javaClass.simpleName}"
        } finally {
            if (tmpMrc.exists()) tmpMrc.delete()
        }
    }

    override fun restoreDonorIcons(localId: String?, backupDirPath: String?): String {
        if (!DonorMetaParser.isSafeId(localId)) return "ERR:Некорректный идентификатор темы-донора"
        if (backupDirPath.isNullOrBlank()) return "ERR:Не указана папка резервных копий"
        val id = localId!!
        val backupFile = File(backupDirPath, "$id.mrc")
        if (!backupFile.isFile || backupFile.length() == 0L) {
            return "ERR:Резервная копия оригинальных значков не найдена"
        }
        val base = resolveThemeDataDir() ?: return "ERR:Папка данных «Тем» недоступна"
        val contentDir = File(base, "content/icons")
        val targetMrc = File(contentDir, "$id.mrc")
        val tmpMrc = File(contentDir, "$id.mrc.restore.tmp")
        return try {
            val (written, sha1) = copyFileWithSha1(backupFile, tmpMrc)
            if (targetMrc.exists() && !targetMrc.delete()) {
                return "ERR:Не удалось удалить текущий файл значков донора"
            }
            if (!tmpMrc.renameTo(targetMrc)) {
                copyFile(tmpMrc, targetMrc)
                tmpMrc.delete()
            }
            "OK:$written:$sha1"
        } catch (e: Exception) {
            "ERR:${e.message ?: e.javaClass.simpleName}"
        } finally {
            if (tmpMrc.exists()) tmpMrc.delete()
        }
    }

    private fun resolveThemeDataDir(): File? {
        for (path in CANDIDATE_DIRS) {
            val f = File(path)
            if (f.isDirectory) return f
        }
        return null
    }

    private fun sha1File(file: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { out ->
                input.copyTo(out, 1 shl 16)
                out.flush()
            }
        }
    }

    private fun copyFileWithSha1(src: File, dst: File): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-1")
        var total = 0L
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                    total += n
                }
                out.flush()
            }
        }
        return total to md.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.US, it) }

    companion object {
        private val CANDIDATE_DIRS = listOf(
            "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data",
            "/sdcard/Android/data/com.android.thememanager/files/MIUI/theme/.data",
        )
    }
}
