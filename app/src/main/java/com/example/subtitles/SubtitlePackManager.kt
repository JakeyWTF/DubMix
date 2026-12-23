package com.example.subtitles

import android.content.Context
import android.os.StatFs
import android.util.Log
import com.example.updates.GitHubUpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Manages two independent, downloadable offline packs stored strictly inside app-private `filesDir`:
 * 1. [SubtitlePackKind.STT_WHISPER_BASE]: `Xenova/whisper-base` (~132 MB, multilingual EN/JA/KO/DE/ZH/FR/ES/RU)
 * 2. [SubtitlePackKind.TRANSLATOR_NLLB]: `Xenova/nllb-200-distilled-600M` (~867 MB, 200 langs -> RU)
 *
 * Neither pack is ever bundled inside the APK.
 * All files are verified for exact byte size + SHA-256 over HTTPS-only redirects before atomic activation.
 */
object SubtitlePackManager {
    private const val TAG = "SubtitlePackManager"
    private const val PREFS_NAME = "dubmix_subtitle_prefs"
    private const val KEY_SRC_LANG = "subtitle_src_lang"
    private const val MANIFEST_FILE = "manifest.json"
    private const val LEGACY_PACK_DIR = "subs_pack"
    private const val MAX_REDIRECTS = 6
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 45_000
    private const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L

    const val STT_PACK_VERSION = "2.0.0"
    const val TR_PACK_VERSION = "2.0.0"

    private data class PackFileSpec(
        val path: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String
    )

    private val WHISPER_BASE_FILES = listOf(
        PackFileSpec(
            path = "encoder_model.onnx",
            url = "https://huggingface.co/Xenova/whisper-base/resolve/main/onnx/encoder_model.onnx",
            sizeBytes = 82_474_863L,
            sha256 = "f0bd7927234639c6e1f293cef18a210cee4e4aea93e200ebbe48e1d7acf6fdb1"
        ),
        PackFileSpec(
            path = "decoder_model_merged_int8.onnx",
            url = "https://huggingface.co/Xenova/whisper-base/resolve/main/onnx/decoder_model_merged_int8.onnx",
            sizeBytes = 53_707_761L,
            sha256 = "f936da4b81f487f8a742554aecc4b8e12ad6121f76d044027f72380139ae869c"
        ),
        PackFileSpec(
            path = "tokenizer.json",
            url = "https://huggingface.co/Xenova/whisper-base/resolve/main/tokenizer.json",
            sizeBytes = 2_480_466L,
            sha256 = "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566"
        )
    )

    private val NLLB_200_FILES = listOf(
        PackFileSpec(
            path = "encoder_model_int8.onnx",
            url = "https://huggingface.co/Xenova/nllb-200-distilled-600M/resolve/main/onnx/encoder_model_int8.onnx",
            sizeBytes = 415_346_576L,
            sha256 = "da9234723304e9f76216b67a43ede4fe65393cbf5942a7e4a84595782a4bc161"
        ),
        PackFileSpec(
            path = "decoder_model_merged_quantized.onnx",
            url = "https://huggingface.co/Xenova/nllb-200-distilled-600M/resolve/main/onnx/decoder_model_merged_quantized.onnx",
            sizeBytes = 475_505_771L,
            sha256 = "dd66608c2a4194e78f95548fa0e64f24302303698c5b09fa8e1f9e16ec00676b"
        ),
        PackFileSpec(
            path = "tokenizer.json",
            url = "https://huggingface.co/Xenova/nllb-200-distilled-600M/resolve/main/tokenizer.json",
            sizeBytes = 17_331_224L,
            sha256 = "8ac789ad7dabea44d41537822d48c516ba358374c51813e2cba78c006e150c94"
        ),
        PackFileSpec(
            path = "config.json",
            url = "https://huggingface.co/Xenova/nllb-200-distilled-600M/resolve/main/config.json",
            sizeBytes = 873L,
            sha256 = "52f035acb54ac80e5ef7fe78d6967f8ddf8e8799f078d1a92a2c8168d8ff4a20"
        )
    )

    private fun defaultSpecsFor(kind: SubtitlePackKind): List<PackFileSpec> = when (kind) {
        SubtitlePackKind.STT_WHISPER_BASE -> WHISPER_BASE_FILES
        SubtitlePackKind.TRANSLATOR_NLLB -> NLLB_200_FILES
    }

    private fun defaultVersionFor(kind: SubtitlePackKind): String = when (kind) {
        SubtitlePackKind.STT_WHISPER_BASE -> STT_PACK_VERSION
        SubtitlePackKind.TRANSLATOR_NLLB -> TR_PACK_VERSION
    }

    private fun activeSpecsFor(context: Context, kind: SubtitlePackKind): List<PackFileSpec> {
        val remoteEntry = GitHubUpdateManager.loadCachedCatalog(context)?.findPack(kind.name)
        return if (remoteEntry != null && remoteEntry.files.isNotEmpty()) {
            remoteEntry.files.map { f ->
                PackFileSpec(path = f.path, url = f.url, sizeBytes = f.sizeBytes, sha256 = f.sha256)
            }
        } else {
            defaultSpecsFor(kind)
        }
    }

    private fun activeVersionFor(context: Context, kind: SubtitlePackKind): String {
        val remoteEntry = GitHubUpdateManager.loadCachedCatalog(context)?.findPack(kind.name)
        return remoteEntry?.version?.takeIf { it.isNotBlank() } ?: defaultVersionFor(kind)
    }

    fun getPackDir(context: Context, kind: SubtitlePackKind): File =
        File(context.filesDir, kind.dirName)

    fun resolvePackFile(context: Context, kind: SubtitlePackKind, relativeName: String): File {
        val dir = getPackDir(context, kind)
        val clean = relativeName.replace('\\', '/').trimStart('/')
        if (clean.contains("..") || clean.contains(':') || clean.isEmpty()) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_UNSAFE_PATH,
                "Некорректный путь к файлу пакета."
            )
        }
        val target = File(dir, clean)
        if (!target.canonicalPath.startsWith(dir.canonicalPath + File.separator)) {
            throw SubtitleEngineException(
                SubtitleErrorCode.PACK_UNSAFE_PATH,
                "Небезопасный путь внутри пакета."
            )
        }
        return target
    }

    fun getPackStatus(context: Context): SubtitlePackStatus {
        val remoteCatalog = GitHubUpdateManager.loadCachedCatalog(context)

        val sttDir = getPackDir(context, SubtitlePackKind.STT_WHISPER_BASE)
        val sttManifestVer = readInstalledVersion(sttDir)
        val sttOk = isInstalledFromManifest(sttDir, WHISPER_BASE_FILES)
        val sttBytes = if (sttOk) computeDirBytes(sttDir) else 0L
        val sttRemoteVer = remoteCatalog?.findPack(SubtitlePackKind.STT_WHISPER_BASE.name)?.version.orEmpty()
        val sttUpdate = sttOk && sttRemoteVer.isNotEmpty() &&
            GitHubUpdateManager.compareVersions(sttRemoteVer, sttManifestVer.ifEmpty { STT_PACK_VERSION }) > 0

        val trDir = getPackDir(context, SubtitlePackKind.TRANSLATOR_NLLB)
        val trManifestVer = readInstalledVersion(trDir)
        val trOk = isInstalledFromManifest(trDir, NLLB_200_FILES)
        val trBytes = if (trOk) computeDirBytes(trDir) else 0L
        val trRemoteVer = remoteCatalog?.findPack(SubtitlePackKind.TRANSLATOR_NLLB.name)?.version.orEmpty()
        val trUpdate = trOk && trRemoteVer.isNotEmpty() &&
            GitHubUpdateManager.compareVersions(trRemoteVer, trManifestVer.ifEmpty { TR_PACK_VERSION }) > 0

        return SubtitlePackStatus(
            sttInstalled = sttOk,
            sttBytes = sttBytes,
            sttVersion = if (sttOk) sttManifestVer.ifEmpty { STT_PACK_VERSION } else "",
            sttRemoteVersion = sttRemoteVer,
            sttUpdateAvailable = sttUpdate,
            translatorInstalled = trOk,
            translatorBytes = trBytes,
            translatorVersion = if (trOk) trManifestVer.ifEmpty { TR_PACK_VERSION } else "",
            translatorRemoteVersion = trRemoteVer,
            translatorUpdateAvailable = trUpdate
        )
    }

    fun loadSourceLang(context: Context): SubtitleSourceLang {
        val code = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SRC_LANG, SubtitleSourceLang.AUTO.code)
            .orEmpty()
        return SubtitleSourceLang.fromCode(code)
    }

    fun saveSourceLang(context: Context, lang: SubtitleSourceLang) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SRC_LANG, lang.code)
            .apply()
    }

    fun getLegacyPackBytes(context: Context): Long {
        val legacy = File(context.filesDir, LEGACY_PACK_DIR)
        return if (legacy.exists()) computeDirBytes(legacy) else 0L
    }

    suspend fun deleteLegacyPack(context: Context) = withContext(Dispatchers.IO) {
        deleteRecursivelySafe(File(context.filesDir, LEGACY_PACK_DIR))
        deleteRecursivelySafe(File(context.filesDir, "subs_pack_staging"))
        deleteRecursivelySafe(File(context.filesDir, "subs_pack_backup"))
    }

    suspend fun downloadPack(
        context: Context,
        kind: SubtitlePackKind,
        onProgress: (progress: Float, message: String) -> Unit
    ): SubtitlePackStatus = withContext(Dispatchers.IO) {
        val specs = activeSpecsFor(context, kind)
        val targetVersion = activeVersionFor(context, kind)
        val packDir = getPackDir(context, kind)
        val stagingDir = File(context.filesDir, "${kind.dirName}_staging")
        val backupDir = File(context.filesDir, "${kind.dirName}_backup")
        val totalExpectedBytes = specs.sumOf { it.sizeBytes }

        try {
            onProgress(0.01f, "Проверка свободного места...")
            val available = getAvailableInternalBytes(context)
            val needed = totalExpectedBytes + FREE_SPACE_MARGIN_BYTES
            if (available < needed) {
                throw SubtitleEngineException(
                    SubtitleErrorCode.PACK_INSUFFICIENT_SPACE,
                    "Недостаточно памяти: свободно ${formatSizeMb(available)}, нужно около ${formatSizeMb(needed)}."
                )
            }

            if (!stagingDir.exists()) stagingDir.mkdirs()
            val canonicalStagingRoot = stagingDir.canonicalPath + File.separator
            var cumulativeBytes = 0L

            for ((idx, spec) in specs.withIndex()) {
                currentCoroutineContext().ensureActive()
                val targetFile = File(stagingDir, spec.path)
                if (!targetFile.canonicalPath.startsWith(canonicalStagingRoot)) {
                    throw SubtitleEngineException(
                        SubtitleErrorCode.PACK_UNSAFE_PATH,
                        "Небезопасный путь сохранения: ${spec.path}"
                    )
                }
                targetFile.parentFile?.mkdirs()

                // Resume-safe reuse of already-downloaded & SHA-256-verified files
                if (targetFile.exists() && targetFile.length() == spec.sizeBytes) {
                    val existingSha = computeSha256(targetFile)
                    if (existingSha.equals(spec.sha256, ignoreCase = true)) {
                        cumulativeBytes += spec.sizeBytes
                        val p = (cumulativeBytes.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0.02f, 0.96f)
                        onProgress(p, "Файл проверен (${idx + 1}/${specs.size}): ${spec.path}")
                        continue
                    }
                    targetFile.delete()
                }

                val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
                if (partFile.exists()) partFile.delete()

                onProgress(
                    (cumulativeBytes.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0.02f, 0.96f),
                    "Загрузка ${kind.displayLabel} (${idx + 1}/${specs.size}): ${spec.path}..."
                )

                var conn: HttpURLConnection? = null
                try {
                    conn = openHttpsWithRedirects(spec.url)
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        throw SubtitleEngineException(
                            SubtitleErrorCode.ENGINE_FAILED,
                            "Сервер вернул код $code при загрузке ${spec.path}. Повторите попытку позже."
                        )
                    }

                    val md = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(64 * 1024)
                    var fileWritten = 0L
                    var lastReported = cumulativeBytes

                    BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                        BufferedOutputStream(FileOutputStream(partFile), 64 * 1024).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buf)
                                if (read <= 0) break
                                fileWritten += read
                                if (fileWritten > spec.sizeBytes) {
                                    throw SubtitleEngineException(
                                        SubtitleErrorCode.PACK_CORRUPTED,
                                        "Размер ${spec.path} превысил ожидаемый."
                                    )
                                }
                                md.update(buf, 0, read)
                                output.write(buf, 0, read)

                                val doneNow = cumulativeBytes + fileWritten
                                if (doneNow - lastReported >= 1024 * 1024L || fileWritten == spec.sizeBytes) {
                                    lastReported = doneNow
                                    val frac = (doneNow.toFloat() / totalExpectedBytes.toFloat()).coerceIn(0.02f, 0.96f)
                                    onProgress(
                                        frac,
                                        "${kind.displayLabel}: ${formatSizeMb(doneNow)} / ${formatSizeMb(totalExpectedBytes)} (${spec.path})"
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (fileWritten != spec.sizeBytes) {
                        partFile.delete()
                        throw SubtitleEngineException(
                            SubtitleErrorCode.PACK_CORRUPTED,
                            "Неполная загрузка ${spec.path} (${formatSizeMb(fileWritten)} из ${formatSizeMb(spec.sizeBytes)}). Нажмите ещё раз, чтобы продолжить."
                        )
                    }

                    val actualSha = digestToHex(md.digest())
                    if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                        partFile.delete()
                        throw SubtitleEngineException(
                            SubtitleErrorCode.PACK_CORRUPTED,
                            "Ошибка контрольной суммы SHA-256 для ${spec.path}. Повторите загрузку."
                        )
                    }

                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }
                    cumulativeBytes += fileWritten
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            }

            // Write local manifest marker
            val manifest = JSONObject().apply {
                put("kind", kind.name)
                put("version", targetVersion)
                put("totalBytes", totalExpectedBytes)
                val arr = JSONArray()
                specs.forEach { s ->
                    arr.put(JSONObject().apply {
                        put("path", s.path)
                        put("sizeBytes", s.sizeBytes)
                        put("sha256", s.sha256)
                    })
                }
                put("files", arr)
            }
            File(stagingDir, MANIFEST_FILE).writeText(manifest.toString(2), Charsets.UTF_8)

            // Atomic directory swap
            onProgress(0.98f, "Активация ${kind.displayLabel}...")
            deleteRecursivelySafe(backupDir)
            if (packDir.exists()) {
                if (!packDir.renameTo(backupDir)) {
                    deleteRecursivelySafe(packDir)
                }
            }
            if (!stagingDir.renameTo(packDir)) {
                if (backupDir.exists()) backupDir.renameTo(packDir)
                throw SubtitleEngineException(
                    SubtitleErrorCode.ENGINE_FAILED,
                    "Не удалось сохранить пакет во внутреннее хранилище."
                )
            }
            deleteRecursivelySafe(backupDir)

            onProgress(1f, "${kind.displayLabel} готов.")
            getPackStatus(context)
        } catch (ce: CancellationException) {
            deleteRecursivelySafe(stagingDir)
            throw ce
        } catch (e: SubtitleEngineException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Download failed for ${kind.name}: ${e.javaClass.simpleName}: ${e.message}")
            throw SubtitleEngineException(
                SubtitleErrorCode.ENGINE_FAILED,
                "Ошибка сети при загрузке ${kind.displayLabel} (${e.javaClass.simpleName}). Нажмите ещё раз, чтобы продолжить.",
                e
            )
        }
    }

    suspend fun deletePack(context: Context, kind: SubtitlePackKind): SubtitlePackStatus = withContext(Dispatchers.IO) {
        deleteRecursivelySafe(getPackDir(context, kind))
        deleteRecursivelySafe(File(context.filesDir, "${kind.dirName}_staging"))
        deleteRecursivelySafe(File(context.filesDir, "${kind.dirName}_backup"))
        getPackStatus(context)
    }

    fun formatSizeMb(bytes: Long): String {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }

    private fun readInstalledVersion(dir: File): String {
        return try {
            val manifest = File(dir, MANIFEST_FILE)
            if (!manifest.exists() || manifest.length() <= 2L) return ""
            JSONObject(manifest.readText(Charsets.UTF_8)).optString("version", "").trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isInstalledFromManifest(dir: File, fallbackSpecs: List<PackFileSpec>): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val manifest = File(dir, MANIFEST_FILE)
        if (!manifest.exists() || manifest.length() <= 2L) return false
        return try {
            val obj = JSONObject(manifest.readText(Charsets.UTF_8))
            val filesArr = obj.optJSONArray("files")
            if (filesArr != null && filesArr.length() > 0) {
                for (i in 0 until filesArr.length()) {
                    val fObj = filesArr.optJSONObject(i) ?: return false
                    val path = fObj.optString("path", "")
                    val size = fObj.optLong("sizeBytes", 0L)
                    if (path.isEmpty() || size <= 0L) return false
                    val f = File(dir, path)
                    if (!f.exists() || !f.isFile || f.length() != size) return false
                }
                true
            } else {
                fallbackSpecs.all { spec ->
                    val f = File(dir, spec.path)
                    f.exists() && f.isFile && f.length() == spec.sizeBytes
                }
            }
        } catch (_: Exception) {
            fallbackSpecs.all { spec ->
                val f = File(dir, spec.path)
                f.exists() && f.isFile && f.length() == spec.sizeBytes
            }
        }
    }

    private fun openHttpsWithRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = try {
                URI(currentUrl)
            } catch (_: Exception) {
                throw SubtitleEngineException(
                    SubtitleErrorCode.ENGINE_FAILED,
                    "Некорректный адрес загрузки пакета."
                )
            }
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                throw SubtitleEngineException(
                    SubtitleErrorCode.PACK_UNSAFE_PATH,
                    "Отклонён небезопасный редирект (требуется HTTPS)."
                )
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "DubMix-Android/1.2")
                setRequestProperty("Accept", "*/*")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw SubtitleEngineException(
                        SubtitleErrorCode.ENGINE_FAILED,
                        "Пустой заголовок перенаправления."
                    )
                }
                currentUrl = uri.resolve(location).toString()
            } else {
                return conn
            }
        }
        throw SubtitleEngineException(
            SubtitleErrorCode.ENGINE_FAILED,
            "Слишком много перенаправлений при загрузке пакета."
        )
    }

    private fun computeDirBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var sum = 0L
        dir.walkTopDown().forEach { f -> if (f.isFile) sum += f.length() }
        return sum
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return digestToHex(md.digest())
    }

    private fun digestToHex(digest: ByteArray): String {
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }

    private fun getAvailableInternalBytes(context: Context): Long {
        return try {
            StatFs(context.filesDir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    private fun deleteRecursivelySafe(dir: File) {
        try {
            if (dir.exists()) dir.deleteRecursively()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete ${dir.name}: ${e.message}")
        }
    }
}
