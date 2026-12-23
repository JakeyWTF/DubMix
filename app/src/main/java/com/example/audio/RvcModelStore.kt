package com.example.audio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.ui.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Manages 100% offline local storage, discovery, zero-permission SAF import (`.onnx` and `.zip`),
 * and automatic one-time unpacking of any bundled archives placed in `app/src/main/assets/rvc_models/`.
 *
 * Folder layout (created automatically; NO broad storage permissions required):
 * ```
 * <internal>/
 * ├── models/
 * │   ├── dtln_model_1.onnx
 * │   └── dtln_model_2.onnx
 * └── rvc_models/
 *     ├── base/
 *     │   ├── contentvec.onnx      (or hubert_base.onnx — 16 kHz mono Float32 speech encoder)
 *     │   └── rmvpe.onnx           (optional F0 pitch/emotion extractor; falls back to built-in YIN)
 *     └── voices/
 *         └── <voice_name>.onnx    (RVC v2 Synth ONNX model, FP16/INT8 recommended)
 * ```
 */
object RvcModelStore {
    private const val TAG = "RvcModelStore"
    const val ROOT_DIR_NAME = "rvc_models"
    const val BASE_SUBDIR = "base"
    const val VOICES_SUBDIR = "voices"
    const val ASSETS_BUNDLE_DIR = "rvc_models"

    private const val MIN_MODEL_BYTES = 1024L
    private const val MAX_ENTRY_BYTES = 1_200L * 1024L * 1024L // 1.2 GB zip-bomb guard per file
    private const val MAX_ARCHIVE_TOTAL_BYTES = 3_000L * 1024L * 1024L // 3.0 GB total guard
    private const val MAX_CACHE_ZIP_BYTES = 600L * 1024L * 1024L // Use ZipFile central directory up to 600 MB
    private const val MAX_NESTED_ZIP_DEPTH = 2
    private const val COPY_BUFFER_SIZE = 64 * 1024 // 64 KB streaming buffer (safe for 4-6 GB RAM)
    private const val UNPACK_MARKER_FILE = ".bundled_unpacked_v1"

    private val ENCODER_KEYWORDS = listOf("contentvec", "content_vec", "hubert", "hubert_base", "tone_encoder")
    private val RMVPE_KEYWORDS = listOf("rmvpe", "f0_extractor", "crepe")
    private val DTLN_KEYWORDS = listOf("dtln")
    private val ONNX_PRODUCER_MARKERS = listOf("onnx", "pytorch", "tf2onnx", "skl2onnx", "keras2onnx", "torch")

    fun ensureInternalDirs(context: Context): Pair<File, File> {
        val root = File(context.filesDir, ROOT_DIR_NAME)
        val base = File(root, BASE_SUBDIR).apply { mkdirs() }
        val voices = File(root, VOICES_SUBDIR).apply { mkdirs() }
        DtlnOnnxDenoiser.modelsDir(context)
        try {
            context.getExternalFilesDir(null)?.let { ext ->
                File(ext, "$ROOT_DIR_NAME/$BASE_SUBDIR").mkdirs()
                File(ext, "$ROOT_DIR_NAME/$VOICES_SUBDIR").mkdirs()
            }
        } catch (_: Exception) {
        }
        return base to voices
    }

    /**
     * Automatically unpacks any `.zip` bundles or `.onnx` files found in `app/src/main/assets/rvc_models/`
     * on first launch (or if the bundled asset list changed). Safe no-op if `assets/rvc_models/` is empty.
     */
    suspend fun unpackBundledAssetsIfNeeded(
        context: Context,
        onStatus: ((fileName: String, extractedCount: Int) -> Unit)? = null
    ): List<RvcModelInfo> = withContext(Dispatchers.IO) {
        val assets = context.assets
        val assetEntries = try {
            assets.list(ASSETS_BUNDLE_DIR)?.filter { it.isNotBlank() }?.sorted().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        if (assetEntries.isEmpty()) return@withContext emptyList()

        val (baseDir, voicesDir) = ensureInternalDirs(context)
        val dtlnDir = DtlnOnnxDenoiser.modelsDir(context)
        val marker = File(baseDir.parentFile, UNPACK_MARKER_FILE)
        val signature = assetEntries.joinToString("|")
        if (marker.exists() && runCatching { marker.readText().trim() }.getOrNull() == signature) {
            return@withContext emptyList()
        }

        val extracted = mutableListOf<RvcModelInfo>()
        for (entryName in assetEntries) {
            currentCoroutineContext().ensureActive()
            val assetPath = "$ASSETS_BUNDLE_DIR/$entryName"
            val lower = entryName.lowercase()
            try {
                when {
                    lower.endsWith(".zip") -> {
                        assets.open(assetPath).use { stream ->
                            val skipped = mutableListOf<String>()
                            val list = extractZipStream(
                                inputStream = stream,
                                baseDir = baseDir,
                                voicesDir = voicesDir,
                                dtlnDir = dtlnDir,
                                lang = "ru",
                                depth = 0,
                                skippedNames = skipped,
                                onProgress = { name, count -> onStatus?.invoke(name, count) }
                            )
                            extracted.addAll(list)
                        }
                    }
                    lower.endsWith(".onnx") -> {
                        val safeName = sanitizeModelFileName(entryName)
                        val kind = classifyModelFileName(safeName)
                        val targetDir = targetDirForKind(kind, baseDir, voicesDir, dtlnDir)
                        onStatus?.invoke(safeName, extracted.size)
                        assets.open(assetPath).use { stream ->
                            val saved = streamToSafeFile(stream, targetDir, safeName, "ru")
                            if (kind == RvcModelKind.DTLN) DtlnOnnxDenoiser.clearCache()
                            extracted.add(toModelInfo(saved, kind))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unpack bundled asset $assetPath: ${e.message}", e)
            }
        }

        if (extracted.isNotEmpty()) {
            runCatching { marker.writeText(signature) }
            Log.i(TAG, "Unpacked ${extracted.size} bundled model(s) from assets/$ASSETS_BUNDLE_DIR")
        }
        extracted
    }

    /**
     * Scans internal app storage, app-specific external files dir, and `files/models/` (DTLN)
     * for installed `.onnx` models. Automatically migrates misplaced encoder/RMVPE files from voices/ to base/.
     */
    fun scanModels(context: Context): RvcModelInventory {
        val (internalBase, internalVoices) = ensureInternalDirs(context)
        val internalRoot = internalBase.parentFile
        val externalRoot = try {
            context.getExternalFilesDir(null)?.let { File(it, ROOT_DIR_NAME) }
        } catch (_: Exception) {
            null
        }

        val baseDirs = listOfNotNull(
            internalBase,
            externalRoot?.let { File(it, BASE_SUBDIR) }
        ).filter { it.exists() && it.isDirectory }

        val voiceDirs = listOfNotNull(
            internalVoices,
            externalRoot?.let { File(it, VOICES_SUBDIR) }
        ).filter { it.exists() && it.isDirectory }

        // Auto-migrate any misplaced encoder or RMVPE files found in voiceDirs to baseDirs
        for (dir in voiceDirs) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!isValidOnnxFile(f)) continue
                val lower = f.name.lowercase()
                val isEnc = ENCODER_KEYWORDS.any { lower.contains(it) } || (lower.contains("content") && lower.contains("vec"))
                val isRmv = RMVPE_KEYWORDS.any { lower.contains(it) }
                if (isEnc || isRmv) {
                    val targetBaseDir = internalBase
                    targetBaseDir.mkdirs()
                    val dest = File(targetBaseDir, f.name)
                    if (!dest.exists()) {
                        runCatching {
                            if (!f.renameTo(dest)) {
                                f.copyTo(dest, overwrite = true)
                                f.delete()
                            }
                        }
                    } else {
                        runCatching { f.delete() }
                    }
                }
            }
        }

        var encoder: RvcModelInfo? = null
        var rmvpe: RvcModelInfo? = null
        val voicesMap = linkedMapOf<String, RvcModelInfo>()

        for (dir in baseDirs) {
            val files = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: continue
            for (f in files) {
                if (!isValidOnnxFile(f)) continue
                val lower = f.name.lowercase()
                when {
                    encoder == null && (ENCODER_KEYWORDS.any { lower.contains(it) } || (lower.contains("content") && lower.contains("vec"))) -> {
                        encoder = toModelInfo(f, RvcModelKind.ENCODER)
                    }
                    rmvpe == null && RMVPE_KEYWORDS.any { lower.contains(it) } -> {
                        rmvpe = toModelInfo(f, RvcModelKind.RMVPE)
                    }
                }
            }
        }

        for (dir in voiceDirs) {
            val files = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: continue
            for (f in files) {
                if (!isValidOnnxFile(f)) continue
                val lower = f.name.lowercase()
                if (encoder == null && (ENCODER_KEYWORDS.any { lower.contains(it) } || (lower.contains("content") && lower.contains("vec")))) {
                    encoder = toModelInfo(f, RvcModelKind.ENCODER)
                } else if (rmvpe == null && RMVPE_KEYWORDS.any { lower.contains(it) }) {
                    rmvpe = toModelInfo(f, RvcModelKind.RMVPE)
                } else {
                    val info = toModelInfo(f, RvcModelKind.VOICE)
                    voicesMap.putIfAbsent(info.name.lowercase(), info)
                }
            }
        }

        val dtlnDir = DtlnOnnxDenoiser.modelsDir(context)
        val dtlnFiles = dtlnDir.listFiles()
            ?.filter { isValidOnnxFile(it) && DTLN_KEYWORDS.any { kw -> it.name.lowercase().contains(kw) } }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()

        return RvcModelInventory(
            encoder = encoder,
            rmvpe = rmvpe,
            voices = voicesMap.values.sortedBy { it.displayName.lowercase() },
            dtlnFiles = dtlnFiles,
            primaryRootDir = internalRoot,
            externalRootDir = externalRoot
        )
    }

    /**
     * Streams a user-selected `.onnx` model OR `.zip` archive via zero-permission SAF (`OpenDocument` / `OpenMultipleDocuments`).
     * Automatically detects ZIP archives by extension, MIME type, or `PK` magic bytes, copies ZIPs to cache
     * to extract via `ZipFile` (handles Windows/Russian CP866/CP1251 zips, central directory, Zip64, nested zips)
     * with safe fallback to `ZipInputStream`. Strictly defends against Zip-Slip and Zip-Bomb attacks.
     */
    suspend fun importModelOrArchiveFromUri(
        context: Context,
        uri: Uri,
        explicitKind: RvcModelKind? = null,
        lang: String = "ru",
        onProgress: ((fileName: String, extractedCount: Int) -> Unit)? = null
    ): List<RvcModelInfo> = withContext(Dispatchers.IO) {
        val rawDisplayName = queryDisplayName(context, uri)
        val safeName = sanitizeModelFileName(rawDisplayName ?: "selected_file")
        val lower = safeName.lowercase()
        val mimeType = runCatching { context.contentResolver.getType(uri)?.lowercase().orEmpty() }.getOrDefault("")
        val declaredSize = queryFileSize(context, uri)
        val (baseDir, voicesDir) = ensureInternalDirs(context)
        val dtlnDir = DtlnOnnxDenoiser.modelsDir(context)

        Log.i(TAG, "Importing URI=$uri displayName=$rawDisplayName mime=$mimeType size=$declaredSize")
        onProgress?.invoke(safeName, 0)

        try {
            openUriInputStream(context, uri).use { rawIn ->
                val bis = BufferedInputStream(rawIn, COPY_BUFFER_SIZE)
                val header = peekHeader(bis, 4096)
                val isZipMagic = isZipMagicBytes(header)
                val isZipMime = mimeType == "application/zip" ||
                    mimeType == "application/x-zip-compressed" ||
                    mimeType == "application/x-zip"
                val isZip = lower.endsWith(".zip") || isZipMagic || isZipMime
                val isOnnxByExtOrHeader = lower.endsWith(".onnx") ||
                    lower.endsWith(".onnx.bin") ||
                    (explicitKind != null && header.isNotEmpty()) ||
                    looksLikeOnnxProtobuf(header)

                when {
                    isZip -> {
                        val skippedNames = mutableListOf<String>()
                        val extracted = extractZipFromStream(
                            context = context,
                            stream = bis,
                            declaredSize = declaredSize,
                            baseDir = baseDir,
                            voicesDir = voicesDir,
                            dtlnDir = dtlnDir,
                            lang = lang,
                            skippedNames = skippedNames,
                            onProgress = onProgress
                        )
                        if (extracted.isEmpty()) {
                            val details = if (skippedNames.isNotEmpty()) {
                                val sample = skippedNames.distinct().take(4).joinToString(", ")
                                "\n${if (lang == "ru") "Найдены файлы" else "Found files"}: $sample. " +
                                    Strings.get("rvc_import_only_onnx_hint", lang)
                            } else {
                                ""
                            }
                            throw RvcConversionException(
                                RvcErrorCode.IMPORT_ERROR,
                                Strings.get("rvc_import_no_onnx", lang) + details
                            )
                        }
                        if (extracted.any { it.kind == RvcModelKind.DTLN }) DtlnOnnxDenoiser.clearCache()
                        Log.i(TAG, "Unpacked ${extracted.size} model(s) from archive $safeName: ${extracted.map { it.file.name }}")
                        extracted
                    }
                    isOnnxByExtOrHeader -> {
                        val finalFileName = when {
                            lower.endsWith(".onnx") -> safeName
                            lower.endsWith(".onnx.bin") -> safeName.removeSuffix(".bin").removeSuffix(".BIN")
                            else -> "${safeName.substringBeforeLast('.')}.onnx"
                        }
                        val kind = explicitKind ?: classifyModelFileName(finalFileName)
                        val targetDir = targetDirForKind(kind, baseDir, voicesDir, dtlnDir)
                        onProgress?.invoke(finalFileName, 0)
                        val saved = streamToSafeFile(bis, targetDir, finalFileName, lang)
                        if (kind == RvcModelKind.DTLN) DtlnOnnxDenoiser.clearCache()
                        Log.i(TAG, "Imported $kind model: ${saved.absolutePath} (${saved.length()} bytes)")
                        listOf(toModelInfo(saved, kind))
                    }
                    else -> {
                        val shown = safeName.ifBlank { mimeType.ifBlank { "file" } }
                        throw RvcConversionException(
                            RvcErrorCode.IMPORT_ERROR,
                            if (lang == "ru") {
                                "Неподдерживаемый файл «$shown». Выберите модель .onnx или .zip архив с моделями."
                            } else {
                                "Unsupported file \"$shown\". Select an .onnx model or a .zip archive containing .onnx models."
                            }
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RvcConversionException) {
            Log.w(TAG, "RVC import rejected: ${e.message}")
            throw e
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException reading URI=$uri", e)
            throw RvcConversionException(
                RvcErrorCode.IMPORT_ERROR,
                if (lang == "ru") "Нет доступа к выбранному файлу. Попробуйте скопировать его в «Загрузки»." else "Permission denied reading file. Try copying it to Downloads.",
                e
            )
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM unpacking URI=$uri", e)
            throw RvcConversionException(
                RvcErrorCode.OUT_OF_MEMORY,
                if (lang == "ru") "Недостаточно памяти при распаковке модели" else "Out of memory while unpacking model",
                e
            )
        } catch (e: Exception) {
            Log.e(TAG, "Import failed for URI=$uri: ${e.message}", e)
            throw RvcConversionException(
                RvcErrorCode.IMPORT_ERROR,
                if (lang == "ru") {
                    "Ошибка импорта/распаковки: ${e.message ?: e.javaClass.simpleName}"
                } else {
                    "Import/unpack failed: ${e.message ?: e.javaClass.simpleName}"
                },
                e
            )
        }
    }

    /** Backwards-compatible single-model helper. */
    suspend fun importModelFromUri(
        context: Context,
        uri: Uri,
        explicitKind: RvcModelKind? = null,
        lang: String = "ru"
    ): RvcModelInfo = importModelOrArchiveFromUri(context, uri, explicitKind, lang).first()

    /**
     * Prefers copying ZIP to a temporary cache file and extracting with [ZipFile] (handles central directory,
     * stored entries, Zip64, and Cyrillic Windows encodings reliably). Falls back to [ZipInputStream] if the
     * archive is huge or cache space is unavailable.
     */
    private suspend fun extractZipFromStream(
        context: Context,
        stream: BufferedInputStream,
        declaredSize: Long,
        baseDir: File,
        voicesDir: File,
        dtlnDir: File,
        lang: String,
        skippedNames: MutableList<String>,
        onProgress: ((fileName: String, extractedCount: Int) -> Unit)?
    ): List<RvcModelInfo> {
        val usableCache = context.cacheDir.usableSpace
        val canCache = declaredSize in 1L..MAX_CACHE_ZIP_BYTES && usableCache > declaredSize + 16L * 1024L * 1024L
        if (!canCache && declaredSize > MAX_CACHE_ZIP_BYTES) {
            return extractZipStream(stream, baseDir, voicesDir, dtlnDir, lang, 0, skippedNames, onProgress)
        }

        val tempZip = File.createTempFile("dubmix_import_", ".zip", context.cacheDir)
        return try {
            var copied = 0L
            val buf = ByteArray(COPY_BUFFER_SIZE)
            BufferedOutputStream(FileOutputStream(tempZip), COPY_BUFFER_SIZE).use { out ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stream.read(buf)
                    if (n <= 0) break
                    copied += n
                    if (copied > MAX_ARCHIVE_TOTAL_BYTES) {
                        throw RvcConversionException(
                            RvcErrorCode.IMPORT_ERROR,
                            if (lang == "ru") "Архив превышает безопасный лимит размера" else "Archive exceeds safe size limit"
                        )
                    }
                    out.write(buf, 0, n)
                }
                out.flush()
            }
            if (copied < 22L) {
                throw RvcConversionException(
                    RvcErrorCode.IMPORT_ERROR,
                    if (lang == "ru") "Выбранный ZIP-файл пуст или повреждён" else "Selected ZIP file is empty or corrupted"
                )
            }
            try {
                extractZipFile(tempZip, baseDir, voicesDir, dtlnDir, lang, 0, skippedNames, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RvcConversionException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ZipFile failed (${e.message}), retrying via ZipInputStream")
                tempZip.inputStream().use { fis ->
                    extractZipStream(fis, baseDir, voicesDir, dtlnDir, lang, 0, skippedNames, onProgress)
                }
            }
        } finally {
            runCatching { if (tempZip.exists()) tempZip.delete() }
        }
    }

    private suspend fun extractZipFile(
        zipFileOnDisk: File,
        baseDir: File,
        voicesDir: File,
        dtlnDir: File,
        lang: String,
        depth: Int,
        skippedNames: MutableList<String>,
        onProgress: ((fileName: String, extractedCount: Int) -> Unit)?
    ): List<RvcModelInfo> {
        val charsetsToTry = listOf(
            StandardCharsets.UTF_8,
            runCatching { Charset.forName("CP866") }.getOrNull(),
            runCatching { Charset.forName("windows-1251") }.getOrNull()
        ).filterNotNull()

        var lastError: Exception? = null
        for (cs in charsetsToTry) {
            try {
                val extracted = mutableListOf<RvcModelInfo>()
                var totalBytes = 0L
                ZipFile(zipFileOnDisk, cs).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        currentCoroutineContext().ensureActive()
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val rawName = entry.name ?: continue
                        val normalized = rawName.replace('\\', '/')
                        if (isUnsafeZipPath(normalized) || normalized.contains("__MACOSX/")) continue
                        val leaf = normalized.substringAfterLast('/')
                        if (leaf.isBlank() || leaf.startsWith(".")) continue
                        val leafLower = leaf.lowercase()

                        when {
                            leafLower.endsWith(".onnx") -> {
                                val safeName = sanitizeModelFileName(leaf)
                                val kind = classifyModelFileName(safeName)
                                val targetDir = targetDirForKind(kind, baseDir, voicesDir, dtlnDir)
                                onProgress?.invoke(safeName, extracted.size)
                                val (saved, count) = zf.getInputStream(entry).use { eis ->
                                    saveEntryToSafeFile(eis, targetDir, safeName, lang, totalBytes)
                                }
                                totalBytes += count
                                if (saved != null) {
                                    extracted.add(toModelInfo(saved, kind))
                                }
                            }
                            leafLower.endsWith(".zip") && depth < MAX_NESTED_ZIP_DEPTH -> {
                                onProgress?.invoke(leaf, extracted.size)
                                val nested = zf.getInputStream(entry).use { eis ->
                                    extractZipStream(eis, baseDir, voicesDir, dtlnDir, lang, depth + 1, skippedNames, onProgress)
                                }
                                extracted.addAll(nested)
                            }
                            else -> {
                                if (skippedNames.size < 20) skippedNames.add(leaf)
                            }
                        }
                    }
                }
                return extracted
            } catch (e: CancellationException) {
                throw e
            } catch (e: RvcConversionException) {
                throw e
            } catch (e: IllegalArgumentException) {
                // Usually malformed entry name charset — retry with next charset
                lastError = e
                Log.w(TAG, "ZipFile charset ${cs.name()} failed: ${e.message}")
            } catch (e: Exception) {
                lastError = e
                break
            }
        }
        throw lastError ?: RvcConversionException(
            RvcErrorCode.IMPORT_ERROR,
            if (lang == "ru") "Не удалось прочитать ZIP-архив" else "Failed to read ZIP archive"
        )
    }

    /**
     * Streams a ZIP archive directly to disk with strict Zip-Slip and Zip-Bomb protections.
     * Supports nested `.zip` archives up to [MAX_NESTED_ZIP_DEPTH].
     */
    private suspend fun extractZipStream(
        inputStream: InputStream,
        baseDir: File,
        voicesDir: File,
        dtlnDir: File,
        lang: String,
        depth: Int,
        skippedNames: MutableList<String>,
        onProgress: ((fileName: String, extractedCount: Int) -> Unit)? = null
    ): List<RvcModelInfo> {
        val extracted = mutableListOf<RvcModelInfo>()
        var totalExtractedBytes = 0L

        ZipInputStream(BufferedInputStream(inputStream, COPY_BUFFER_SIZE)).use { zis ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zis.nextEntry ?: break
                try {
                    val rawEntryName = entry.name ?: ""
                    if (entry.isDirectory) continue

                    val normalized = rawEntryName.replace('\\', '/')
                    if (isUnsafeZipPath(normalized) || normalized.contains("__MACOSX/")) continue
                    val leaf = normalized.substringAfterLast('/')
                    if (leaf.isBlank() || leaf.startsWith(".")) continue
                    val leafLower = leaf.lowercase()

                    when {
                        leafLower.endsWith(".onnx") -> {
                            val safeName = sanitizeModelFileName(leaf)
                            val detectedKind = classifyModelFileName(safeName)
                            val targetDir = targetDirForKind(detectedKind, baseDir, voicesDir, dtlnDir)
                            onProgress?.invoke(safeName, extracted.size)
                            val (saved, count) = saveEntryToSafeFile(zis, targetDir, safeName, lang, totalExtractedBytes)
                            totalExtractedBytes += count
                            if (saved != null) {
                                extracted.add(toModelInfo(saved, detectedKind))
                            }
                        }
                        leafLower.endsWith(".zip") && depth < MAX_NESTED_ZIP_DEPTH -> {
                            onProgress?.invoke(leaf, extracted.size)
                            val nested = extractZipStream(
                                inputStream = NonClosingInputStream(zis),
                                baseDir = baseDir,
                                voicesDir = voicesDir,
                                dtlnDir = dtlnDir,
                                lang = lang,
                                depth = depth + 1,
                                skippedNames = skippedNames,
                                onProgress = onProgress
                            )
                            extracted.addAll(nested)
                        }
                        else -> {
                            if (skippedNames.size < 20) skippedNames.add(leaf)
                        }
                    }
                } finally {
                    runCatching { zis.closeEntry() }
                }
            }
        }
        return extracted
    }

    private suspend fun saveEntryToSafeFile(
        entryStream: InputStream,
        targetDir: File,
        safeName: String,
        lang: String,
        currentTotalBytes: Long
    ): Pair<File?, Long> {
        targetDir.mkdirs()
        val destFile = resolveSafeDest(targetDir, safeName, lang)
        val tmpFile = File(targetDir, "$safeName.unpacking")
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var entryBytes = 0L
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), COPY_BUFFER_SIZE).use { bos ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = entryStream.read(buffer)
                    if (read <= 0) break
                    entryBytes += read
                    if (entryBytes > MAX_ENTRY_BYTES || (currentTotalBytes + entryBytes) > MAX_ARCHIVE_TOTAL_BYTES) {
                        throw RvcConversionException(
                            RvcErrorCode.IMPORT_ERROR,
                            if (lang == "ru") {
                                "Архив превышает безопасный лимит размера при распаковке"
                            } else {
                                "Archive exceeds safe extraction size limit"
                            }
                        )
                    }
                    bos.write(buffer, 0, read)
                }
                bos.flush()
            }
            return if (entryBytes >= MIN_MODEL_BYTES) {
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                destFile to entryBytes
            } else {
                tmpFile.delete()
                null to entryBytes
            }
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
    }

    private fun streamToSafeFile(
        inputStream: InputStream,
        targetDir: File,
        safeName: String,
        lang: String
    ): File {
        targetDir.mkdirs()
        val destFile = resolveSafeDest(targetDir, safeName, lang)
        val tmpFile = File(targetDir, "$safeName.importing")
        var totalBytes = 0L
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), COPY_BUFFER_SIZE).use { bos ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val read = inputStream.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > MAX_ENTRY_BYTES) {
                        throw RvcConversionException(
                            RvcErrorCode.IMPORT_ERROR,
                            if (lang == "ru") "Файл модели слишком большой" else "Model file exceeds size limit"
                        )
                    }
                    bos.write(buffer, 0, read)
                }
                bos.flush()
            }
            if (totalBytes < MIN_MODEL_BYTES) {
                tmpFile.delete()
                throw RvcConversionException(
                    RvcErrorCode.IMPORT_ERROR,
                    if (lang == "ru") "Файл слишком маленький или повреждён" else "File is too small or corrupted"
                )
            }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            return destFile
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
    }

    private fun openUriInputStream(context: Context, uri: Uri): InputStream {
        context.contentResolver.openInputStream(uri)?.let { return it }
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.let { afd ->
            return afd.createInputStream()
        }
        throw RvcConversionException(
            RvcErrorCode.IMPORT_ERROR,
            "Не удалось открыть выбранный файл"
        )
    }

    private fun peekHeader(bis: BufferedInputStream, maxBytes: Int): ByteArray {
        bis.mark(maxBytes)
        val buf = ByteArray(maxBytes)
        var offset = 0
        while (offset < maxBytes) {
            val read = bis.read(buf, offset, maxBytes - offset)
            if (read <= 0) break
            offset += read
        }
        bis.reset()
        return if (offset == maxBytes) buf else buf.copyOf(offset)
    }

    private fun isZipMagicBytes(header: ByteArray): Boolean {
        if (header.size < 4) return false
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (
                (header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                    (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()) ||
                    (header[2] == 0x07.toByte() && header[3] == 0x08.toByte())
                )
    }

    private fun looksLikeOnnxProtobuf(header: ByteArray): Boolean {
        if (header.size < 16) return false
        // Standard ONNX ModelProto starts with field 1 (ir_version, tag 0x08) and varint 1..20
        val startsWithIrVersion = header[0] == 0x08.toByte() && (header[1].toInt() and 0xFF) in 1..20
        if (!startsWithIrVersion) return false
        val ascii = String(header, Charsets.ISO_8859_1).lowercase()
        return ONNX_PRODUCER_MARKERS.any { ascii.contains(it) }
    }

    private fun isUnsafeZipPath(normalized: String): Boolean {
        if (normalized.startsWith("/")) return true
        return normalized.split('/').any { it == ".." }
    }

    /**
     * Verifies canonical destination stays strictly inside [targetDir] (Zip-Slip / path-traversal defense).
     */
    private fun resolveSafeDest(targetDir: File, safeName: String, lang: String): File {
        val destFile = File(targetDir, safeName)
        val canonicalDir = targetDir.canonicalPath + File.separator
        if (!destFile.canonicalPath.startsWith(canonicalDir)) {
            throw RvcConversionException(
                RvcErrorCode.IMPORT_ERROR,
                if (lang == "ru") "Недопустимое имя файла в архиве" else "Invalid file path in archive"
            )
        }
        return destFile
    }

    fun deleteVoiceModel(model: RvcModelInfo): Boolean {
        return try {
            if (model.file.exists()) model.file.delete() else false
        } catch (_: Exception) {
            false
        }
    }

    fun classifyModelFileName(fileName: String): RvcModelKind {
        val lower = fileName.lowercase()
        return when {
            DTLN_KEYWORDS.any { lower.contains(it) } -> RvcModelKind.DTLN
            ENCODER_KEYWORDS.any { lower.contains(it) } || (lower.contains("content") && lower.contains("vec")) -> RvcModelKind.ENCODER
            RMVPE_KEYWORDS.any { lower.contains(it) } -> RvcModelKind.RMVPE
            else -> RvcModelKind.VOICE
        }
    }

    private fun targetDirForKind(
        kind: RvcModelKind,
        baseDir: File,
        voicesDir: File,
        dtlnDir: File
    ): File = when (kind) {
        RvcModelKind.DTLN -> dtlnDir
        RvcModelKind.ENCODER, RvcModelKind.RMVPE -> baseDir
        RvcModelKind.VOICE -> voicesDir
    }

    private fun isValidOnnxFile(file: File): Boolean =
        file.isFile && file.name.lowercase().endsWith(".onnx") && file.length() >= MIN_MODEL_BYTES

    private fun toModelInfo(file: File, kind: RvcModelKind): RvcModelInfo {
        val baseName = file.nameWithoutExtension
        val niceName = baseName
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        return RvcModelInfo(
            name = baseName,
            displayName = niceName.ifBlank { baseName },
            file = file,
            sizeBytes = file.length(),
            kind = kind
        )
    }

    private fun sanitizeModelFileName(raw: String): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\')
        return leaf.replace(Regex("[^a-zA-Z0-9._\\-а-яА-ЯёЁ ()]"), "_")
            .trim()
            .ifBlank { "voice_model.onnx" }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            } ?: uri.lastPathSegment
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    private fun queryFileSize(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private class NonClosingInputStream(private val delegate: InputStream) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun close() {
            // Do not close outer ZipInputStream when reading nested zip entries
        }
    }
}
