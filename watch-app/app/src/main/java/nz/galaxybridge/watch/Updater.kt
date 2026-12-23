package nz.galaxybridge.watch

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Software update from GitHub Releases, over the watch's own Wi-Fi or LTE. Checks the latest
 * release of codemastervy/galaxy-bridge, and if it's newer, downloads WearOSBridge-<version>.apk,
 * checks it against the release's SHA256SUMS.txt and that it's signed with the same key as the
 * installed app, then hands it to PackageInstaller (the watch shows its one-tap confirm).
 * Only ever runs when the user taps Check in Settings; nothing happens in the background.
 */
object Updater {
    private const val TAG = "Updater"
    const val REPO = "codemastervy/galaxy-bridge"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
    private const val MAX_APK = 100L * 1024 * 1024
    private const val MAX_TEXT = 1024 * 1024
    const val ACTION_RESULT = "nz.galaxybridge.watch.UPDATE_RESULT"
    private val APK_NAME = Regex("^WearOSBridge-(\\d+(?:\\.\\d+){0,3})\\.apk$")

    sealed class State {
        object Idle : State()
        object Checking : State()
        data class UpToDate(val version: String) : State()
        data class Available(val release: Release) : State()
        data class Downloading(val percent: Int) : State()
        object Installing : State()
        data class Failed(val message: String) : State()
    }

    data class Release(val version: String, val apkUrl: String, val apkName: String, val sumsUrl: String?, val bytes: Long)

    val state = MutableStateFlow<State>(State.Idle)

    /** Numeric dotted-version compare: "1.10.0" > "1.9.2". Non-numeric parts count as 0. */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Picks the watch APK out of a GitHub "latest release" JSON; null if it isn't there or looks wrong. */
    fun parseRelease(json: JSONObject): Release? {
        val assets = json.optJSONArray("assets") ?: return null
        var apk: Release? = null
        var sums: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name")
            val url = a.optString("browser_download_url")
            if (!url.startsWith(DOWNLOAD_PREFIX)) continue
            if (name == "SHA256SUMS.txt") sums = url
            val m = APK_NAME.matchEntire(name) ?: continue
            apk = Release(m.groupValues[1], url, name, null, a.optLong("size", 0))
        }
        return apk?.copy(sumsUrl = sums)
    }

    /** The checksum for [name] from a SHA256SUMS.txt body ("<hex>  <name>" per line). */
    fun checksumFor(sums: String, name: String): String? = sums.lineSequence()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .firstOrNull { it.size == 2 && it[1].removePrefix("*") == name && it[0].matches(Regex("^[0-9a-fA-F]{64}$")) }
        ?.get(0)?.lowercase()

    suspend fun check(c: Context) = withContext(Dispatchers.IO) {
        state.value = State.Checking
        state.value = runCatching {
            val body = get(API)
            val r = parseRelease(JSONObject(body)) ?: return@runCatching State.Failed("No watch app in the latest release")
            if (isNewer(r.version, BuildConfig.VERSION_NAME)) State.Available(r) else State.UpToDate(BuildConfig.VERSION_NAME)
        }.getOrElse {
            Log.w(TAG, "check", it)
            State.Failed("Couldn't reach GitHub. Is the watch on Wi-Fi?")
        }
    }

    suspend fun install(c: Context, r: Release) = withContext(Dispatchers.IO) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            state.value = State.Failed("Allow 'Install unknown apps' for Wear OS Bridge (scripts/install-watch.sh does this)")
            return@withContext
        }
        val file = File(c.cacheDir, "update.apk")
        try {
            download(r.apkUrl, file, r.bytes)
            val expected = r.sumsUrl?.let { checksumFor(get(it), r.apkName) }
                ?: return@withContext fail("The release has no checksum for ${r.apkName}")
            if (sha256(file) != expected) return@withContext fail("Download was corrupted; try again")
            if (!sameSigner(c, file)) return@withContext fail("This release is signed with a different key than the installed app, so it can't update it. Reinstall with adb.")
            state.value = State.Installing
            commit(c, file)
        } catch (e: Exception) {
            Log.w(TAG, "install", e)
            fail("Update failed: ${e.message?.take(80) ?: "unknown error"}")
        } finally {
            if (state.value !is State.Installing) file.delete()
        }
    }

    private fun fail(message: String) { state.value = State.Failed(message) }

    private fun open(url: String): HttpURLConnection {
        require(url.startsWith("https://")) { "https only" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "WearOSBridge-watch")
            setRequestProperty("Accept", "application/vnd.github+json")
            instanceFollowRedirects = true
        }
    }

    private fun get(url: String): String {
        val conn = open(url)
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.use { readText(it, MAX_TEXT) }
        } finally { conn.disconnect() }
    }

    /** Reads at most [max] bytes: a release description or checksum list is never bigger. */
    internal fun readText(input: java.io.InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toString("UTF-8")
            if (out.size() + n > max) error("Reply too large")
            out.write(buf, 0, n)
        }
    }

    private fun download(url: String, to: File, expectedBytes: Long) {
        val conn = open(url)
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedBytes
            if (total > MAX_APK) error("APK too large")
            var done = 0L
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK) error("APK too large")
                        out.write(buf, 0, n)
                        if (total > 0) state.value = State.Downloading((done * 100 / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        } finally { conn.disconnect() }
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Same package and same signing certificate as the installed app. */
    private fun sameSigner(c: Context, apk: File): Boolean {
        val pm = c.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (archive.packageName != c.packageName) return false
        val mine = pm.getPackageInfo(c.packageName, flags).signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: return false
        val theirs = archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: return false
        return mine == theirs
    }

    private fun commit(c: Context, apk: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
        }
        val sid = pi.createSession(params)
        pi.openSession(sid).use { session ->
            session.openWrite("update", 0, apk.length()).use { o ->
                apk.inputStream().use { it.copyTo(o) }
                session.fsync(o)
            }
            val pending = PendingIntent.getBroadcast(c, sid, Intent(ACTION_RESULT).setClass(c, UpdateResultReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pending.intentSender)
        }
        apk.delete()
    }
}

/** Not exported: PackageInstaller reports through our own PendingIntent. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Updater.ACTION_RESULT) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.state.value = Updater.State.Idle
            else -> Updater.state.value = Updater.State.Failed(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(80) ?: "Install was cancelled")
        }
    }
}
