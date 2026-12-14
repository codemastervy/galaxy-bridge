package nz.galaxybridge.watch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Real app icons for iPhone notifications. The first time a bundle ID shows up, the watch asks
 * the iPhone ("iconReq"); the iPhone looks the app up on the App Store (or draws a symbol for
 * Apple's own apps) and sends back a small PNG ("appIcon"). Icons are cached on the watch, so they
 * work offline after that. A failed lookup is remembered for a day. No icons ship in the APK.
 */
object AppIcons {
    private const val TAG = "AppIcons"
    const val MAX_PNG_BYTES = 48 * 1024
    const val MAX_SIZE_PX = 256
    const val RETRY_AFTER_MS = 24 * 60 * 60 * 1000L

    private val BUNDLE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9_-]*(\\.[A-Za-z0-9_-]+)+$")
    private val memory = ConcurrentHashMap<String, Bitmap>()
    /** Asked this session and not answered yet: don't ask again for every notification. */
    private val asked = ConcurrentHashMap<String, Long>()

    fun isBundleId(id: String) = id.length in 3..155 && BUNDLE_ID.matches(id)

    /** Whether to ask again, given when the last lookup failed (0 = never) and when it was last asked. */
    fun shouldRequest(now: Long, failedAt: Long, askedAt: Long): Boolean =
        (failedAt == 0L || now - failedAt >= RETRY_AFTER_MS) && (askedAt == 0L || now - askedAt >= 10 * 60_000L)

    private fun dir(c: Context) = File(c.filesDir, "appicons").apply { mkdirs() }
    private fun file(c: Context, appId: String) = File(dir(c), appId + ".png")
    private fun failures(c: Context) = c.getSharedPreferences("appIconFailures", Context.MODE_PRIVATE)

    /** The cached icon, or null (and a lookup is requested once, if the iPhone is connected). */
    fun icon(c: Context, appId: String): Bitmap? {
        if (!isBundleId(appId)) return null
        memory[appId]?.let { return it }
        val f = file(c, appId)
        if (f.isFile) {
            BitmapFactory.decodeFile(f.path)?.let { memory[appId] = it; return it }
        }
        request(c, appId)
        return null
    }

    private fun request(c: Context, appId: String) {
        val now = System.currentTimeMillis()
        if (!shouldRequest(now, failures(c).getLong(appId, 0), asked[appId] ?: 0)) return
        if (LinkService.sendFeature("iconReq", JSONObject().put("app", appId))) asked[appId] = now
    }

    /** "appIcon" from the iPhone: {app, png (base64)} or {app, ok:false}. */
    fun receive(c: Context, j: JSONObject) {
        val appId = j.optString("app")
        if (!isBundleId(appId)) return
        asked.remove(appId)
        val png = j.optString("png").takeIf { it.isNotEmpty() && it.length <= MAX_PNG_BYTES * 4 / 3 + 4 }
        val bytes = png?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
        val bitmap = bytes?.takeIf { it.size <= MAX_PNG_BYTES }?.let { decodeChecked(it) }
        if (bitmap == null) {
            failures(c).edit().putLong(appId, System.currentTimeMillis()).apply()
            return
        }
        runCatching { file(c, appId).writeBytes(bytes) }.onFailure { Log.w(TAG, "save failed", it) }
        failures(c).edit().remove(appId).apply()
        memory[appId] = bitmap
    }

    /** Decodes only a real image of sane size; anything else is dropped. */
    private fun decodeChecked(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth !in 1..MAX_SIZE_PX || opts.outHeight !in 1..MAX_SIZE_PX) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    fun clear(c: Context) {
        memory.clear(); asked.clear()
        dir(c).listFiles()?.forEach { it.delete() }
        failures(c).edit().clear().apply()
    }
}
