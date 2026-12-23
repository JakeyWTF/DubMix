package com.example.updates

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.widget.Toast
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class RemotePackFileSpec(
    val path: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String
)

data class RemotePackCatalogEntry(
    val kind: String,
    val version: String,
    val label: String,
    val descriptionRu: String,
    val descriptionEn: String,
    val files: List<RemotePackFileSpec>
)

data class RemoteCatalog(
    val schemaVersion: Int,
    val catalogVersion: String,
    val updatedAt: String,
    val noticeRu: String,
    val noticeEn: String,
    val packs: List<RemotePackCatalogEntry>
) {
    fun findPack(kindName: String): RemotePackCatalogEntry? =
        packs.firstOrNull { it.kind.equals(kindName, ignoreCase = true) }
}

data class GitHubReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

data class GitHubReleaseInfo(
    val hasRelease: Boolean,
    val tagName: String = "",
    val versionName: String = "",
    val releaseNotes: String = "",
    val htmlUrl: String = GitHubUpdateManager.RELEASES_PAGE_URL,
    val publishedAt: String = "",
    val isNewerThanInstalled: Boolean = false,
    val apkAsset: GitHubReleaseAsset? = null
)

data class GitHubUpdateUiState(
    val isChecking: Boolean = false,
    val catalog: RemoteCatalog? = null,
    val release: GitHubReleaseInfo? = null,
    val lastCheckedMs: Long = 0L,
    val catalogError: String? = null,
    val releaseError: String? = null,
    val installedVersionName: String = BuildConfig.VERSION_NAME
) {
    val hasAppUpdate: Boolean get() = release?.isNewerThanInstalled == true
}

/**
 * Fetches strictly data-only remote catalog (`catalog.json`) and checks GitHub Releases
 * from the public repository `https://github.com/JakeyWTF/DubMix`.
 *
 * Security & Google Play Creator Program compliance:
 * - Zero dynamic code loading (data JSON only).
 * - Zero `REQUEST_INSTALL_PACKAGES` permission (opens GitHub Release page in browser via ACTION_VIEW).
 * - HTTPS-only redirects, strict host allowlist, SHA-256 format validation, and 512 KB JSON cap.
 */
object GitHubUpdateManager {
    private const val TAG = "GitHubUpdateManager"
    const val REPO_OWNER = "JakeyWTF"
    const val REPO_NAME = "DubMix"
    const val REPO_URL = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val CATALOG_URL = "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/catalog.json"
    const val LATEST_RELEASE_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases"

    private const val CATALOG_CACHE_FILE = "remote_catalog.json"
    private const val PREFS_NAME = "dubmix_github_updates"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_REDIRECTS = 4
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    private val ALLOWED_FILE_HOSTS = setOf(
        "huggingface.co",
        "hf.co",
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com"
    )

    fun loadCachedCatalog(context: Context): RemoteCatalog? {
        return try {
            val file = File(context.filesDir, CATALOG_CACHE_FILE)
            if (!file.exists() || file.length() <= 2L || file.length() > MAX_JSON_BYTES) return null
            parseAndValidateCatalog(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load cached catalog: ${e.message}")
            null
        }
    }

    fun loadLastCheckedMs(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK_MS, 0L)

    fun saveLastCheckedMs(context: Context, timeMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_CHECK_MS, timeMs)
            .apply()
    }

    suspend fun fetchAndCacheCatalog(context: Context): RemoteCatalog = withContext(Dispatchers.IO) {
        val raw = fetchHttpsText(CATALOG_URL, acceptHeader = "application/json, text/plain")
        val parsed = parseAndValidateCatalog(raw)
        val file = File(context.filesDir, CATALOG_CACHE_FILE)
        val tmp = File(context.filesDir, "$CATALOG_CACHE_FILE.tmp")
        tmp.writeText(raw, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        parsed
    }

    suspend fun fetchLatestRelease(): GitHubReleaseInfo = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsWithRedirects(LATEST_RELEASE_API_URL, "application/vnd.github+json")
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return@withContext GitHubReleaseInfo(
                    hasRelease = false,
                    htmlUrl = RELEASES_PAGE_URL
                )
            }
            if (code !in 200..299) {
                throw IllegalStateException("Сервер обновлений вернул HTTP $code")
            }
            val body = readCappedUtf8(conn)
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val cleanVer = normalizeVersionString(tag)
            val rawHtmlUrl = json.optString("html_url", RELEASES_PAGE_URL).trim()
            val safeHtmlUrl = if (rawHtmlUrl.startsWith("https://github.com/$REPO_OWNER/$REPO_NAME/")) {
                rawHtmlUrl
            } else {
                RELEASES_PAGE_URL
            }
            val notes = json.optString("body", "").trim().take(1200)
            val publishedAt = json.optString("published_at", "").take(10)
            val isNewer = tag.isNotEmpty() && compareVersions(cleanVer, BuildConfig.VERSION_NAME) > 0

            // Parse release assets for APK file
            val assetsArr = json.optJSONArray("assets")
            var apkAsset: GitHubReleaseAsset? = null
            if (assetsArr != null) {
                for (i in 0 until assetsArr.length()) {
                    val a = assetsArr.optJSONObject(i) ?: continue
                    val name = a.optString("name", "").trim()
                    val dlUrl = a.optString("browser_download_url", "").trim()
                    val size = a.optLong("size", 0L)
                    val contentType = a.optString("content_type", "").trim()
                    if (name.endsWith(".apk", ignoreCase = true) ||
                        contentType.equals("application/vnd.android.package-archive", ignoreCase = true)
                    ) {
                        if (isAllowedDownloadUrl(dlUrl)) {
                            apkAsset = GitHubReleaseAsset(name = name, downloadUrl = dlUrl, sizeBytes = size)
                            break
                        }
                    }
                }
            }

            GitHubReleaseInfo(
                hasRelease = tag.isNotEmpty(),
                tagName = tag,
                versionName = cleanVer,
                releaseNotes = notes,
                htmlUrl = safeHtmlUrl,
                publishedAt = publishedAt,
                isNewerThanInstalled = isNewer,
                apkAsset = apkAsset
            )
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * Directly downloads the APK binary into public Downloads directory using system DownloadManager
     * (with native download progress notification), and falls back to a direct download Intent.
     */
    fun downloadApk(context: Context, downloadUrl: String, fileName: String) {
        if (downloadUrl.isBlank()) return
        val safeName = if (fileName.endsWith(".apk", ignoreCase = true)) fileName else "$fileName.apk"
        try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (dm != null) {
                val request = DownloadManager.Request(Uri.parse(downloadUrl)).apply {
                    setTitle(safeName)
                    setDescription("Загрузка обновления DubMix")
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
                    setMimeType("application/vnd.android.package-archive")
                }
                dm.enqueue(request)
                Toast.makeText(
                    context,
                    "Загрузка началась: $safeName сохраняется в папку «Загрузки».",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
        } catch (e: Exception) {
            Log.w(TAG, "DownloadManager enqueue failed: ${e.message}")
        }

        // Direct browser fallback: triggers direct file download
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start direct download intent: ${e.message}")
            Toast.makeText(context, "Не удалось начать загрузку: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun openReleaseInBrowser(context: Context, url: String = RELEASES_PAGE_URL) {
        val safeUrl = if (url.startsWith("https://github.com/$REPO_OWNER/$REPO_NAME")) {
            url
        } else {
            RELEASES_PAGE_URL
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open release URL: ${e.message}")
        }
    }

    fun compareVersions(remote: String, local: String): Int {
        val rParts = normalizeVersionString(remote).split('.').map { it.toIntOrNull() ?: 0 }
        val lParts = normalizeVersionString(local).split('.').map { it.toIntOrNull() ?: 0 }
        val count = maxOf(rParts.size, lParts.size)
        for (i in 0 until count) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r.compareTo(l)
        }
        return 0
    }

    private fun normalizeVersionString(raw: String): String {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        return trimmed.substringBefore('-').substringBefore('+').trim()
    }

    private fun parseAndValidateCatalog(rawJson: String): RemoteCatalog {
        val root = JSONObject(rawJson)
        val schema = root.optInt("schemaVersion", 0)
        if (schema != 1) {
            throw IllegalArgumentException("Неподдерживаемый формат каталога ($schema).")
        }
        val catalogVersion = root.optString("catalogVersion", "").trim().ifEmpty {
            throw IllegalArgumentException("В каталоге отсутствует номер версии.")
        }
        val updatedAt = root.optString("updatedAt", "").trim()
        val noticeRu = root.optString("noticeRu", "").trim()
        val noticeEn = root.optString("noticeEn", "").trim()

        val packsArr = root.optJSONArray("packs")
        val packs = ArrayList<RemotePackCatalogEntry>()
        if (packsArr != null) {
            for (i in 0 until packsArr.length()) {
                val obj = packsArr.optJSONObject(i) ?: continue
                val kind = obj.optString("kind", "").trim()
                val version = obj.optString("version", "").trim()
                val label = obj.optString("label", kind).trim()
                val descRu = obj.optString("descriptionRu", "").trim()
                val descEn = obj.optString("descriptionEn", "").trim()
                val filesArr = obj.optJSONArray("files") ?: continue
                if (kind.isEmpty() || version.isEmpty() || filesArr.length() == 0) continue

                val files = ArrayList<RemotePackFileSpec>(filesArr.length())
                var valid = true
                for (j in 0 until filesArr.length()) {
                    val f = filesArr.optJSONObject(j) ?: run { valid = false; break }
                    val path = f.optString("path", "").trim().replace('\\', '/')
                    val url = f.optString("url", "").trim()
                    val size = f.optLong("sizeBytes", 0L)
                    val sha = f.optString("sha256", "").trim().lowercase()

                    if (!isSafeRelativePath(path) ||
                        !isAllowedDownloadUrl(url) ||
                        size <= 0L ||
                        !SHA256_REGEX.matches(sha)
                    ) {
                        Log.w(TAG, "Rejected invalid catalog file entry: kind=$kind, path=$path")
                        valid = false
                        break
                    }
                    files.add(RemotePackFileSpec(path = path, url = url, sizeBytes = size, sha256 = sha))
                }
                if (valid && files.isNotEmpty()) {
                    packs.add(
                        RemotePackCatalogEntry(
                            kind = kind,
                            version = version,
                            label = label,
                            descriptionRu = descRu,
                            descriptionEn = descEn,
                            files = files
                        )
                    )
                }
            }
        }
        return RemoteCatalog(
            schemaVersion = schema,
            catalogVersion = catalogVersion,
            updatedAt = updatedAt,
            noticeRu = noticeRu,
            noticeEn = noticeEn,
            packs = packs
        )
    }

    private fun isSafeRelativePath(path: String): Boolean =
        path.isNotEmpty() && !path.startsWith("/") && !path.contains("..") && !path.contains(':')

    private fun isAllowedDownloadUrl(url: String): Boolean {
        val uri = try { URI(url) } catch (_: Exception) { return false }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        if (host in ALLOWED_FILE_HOSTS) return true
        return host.endsWith(".huggingface.co") ||
            host.endsWith(".hf.co") ||
            host.endsWith(".githubusercontent.com")
    }

    private fun fetchHttpsText(url: String, acceptHeader: String): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = openHttpsWithRedirects(url, acceptHeader)
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            readCappedUtf8(conn)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun readCappedUtf8(conn: HttpURLConnection): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        BufferedInputStream(conn.inputStream).use { input ->
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > MAX_JSON_BYTES) {
                    throw IllegalStateException("Ответ сервера превышает допустимый размер.")
                }
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun openHttpsWithRedirects(startUrl: String, acceptHeader: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = URI(currentUrl)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                throw SecurityException("Требуется HTTPS-адрес.")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "DubMix-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", acceptHeader)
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
                if (location.isNullOrBlank()) throw IllegalStateException("Пустой редирект.")
                currentUrl = uri.resolve(location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Слишком много перенаправлений.")
    }
}
