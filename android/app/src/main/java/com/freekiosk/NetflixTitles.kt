package com.freekiosk

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.text.Html
import android.util.Base64
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Netflix as a player for approved titles: each home-grid tile opens one title directly in
 * Netflix's player, and [NetflixChildFilter] hides every other Netflix page.
 */
object NetflixTitles {
    /** Tile id that opens Netflix's profile sheet instead of a title. */
    const val PROFILES_ID = "profiles"
    private val TITLE_ID = Regex("^[0-9]{5,12}$")
    private val META = Regex("<meta[^>]*property=\"og:(title|image)\"[^>]*content=\"([^\"]*)\"")
    private const val MAX_PAGE_CHARS = 4_000_000
    private const val POSTER_PX = 256

    /**
     * One launch. [settled]: the player or profile sheet has been reached.
     * [returnTo]: the micro-app that opened the title, null when it was the grid.
     * [packageName]: the app that plays it, Netflix or Disney+.
     * [allowed]: names of the other titles the micro-app offers; any other film is closed.
     * [ready]: the video is playing, so the loading screen and the mute are gone.
     */
    class Session(
        val switching: Boolean,
        val returnTo: Intent? = null,
        val packageName: String = NetflixChildFilter.PACKAGE,
        allowed: List<String> = emptyList(),
    ) {
        private val allowed = allowed.map(::plain).toSet()
        val startedAt = SystemClock.uptimeMillis()
        @Volatile var ready = false
        @Volatile var title: String? = null
        @Volatile var otherOffered = false
        @Volatile var settled = false
        @Volatile var blockedSince = 0L

        fun allows(name: String): Boolean = plain(name) in allowed
    }

    /** Names differ in punctuation and case between a title's web page and the player. */
    fun plain(name: String): String = name.lowercase().filter(Char::isLetterOrDigit)

    @Volatile var onSession: (() -> Unit)? = null
    @Volatile var session: Session? = null
        set(value) {
            field = value
            onSession?.invoke()
        }

    data class Info(val name: String, val posterUrl: String?)

    fun isTile(packageName: String, id: String): Boolean =
        packageName == NetflixChildFilter.PACKAGE && (id == PROFILES_ID || TITLE_ID.matches(id))

    fun launchIntent(id: String): Intent {
        val path = if (id == PROFILES_ID) "browse" else "watch/$id"
        return Intent(Intent.ACTION_VIEW, Uri.parse("https://www.netflix.com/$path"))
            .setPackage(NetflixChildFilter.PACKAGE)
    }

    /** Id of the micro-app that lists only the approved titles of this app. */
    fun pageFor(packageName: String): String? = when (packageName) {
        NetflixChildFilter.PACKAGE -> "netflix"
        DisneyTitles.PACKAGE -> "disney"
        else -> null
    }

    /** True when the grid offers Netflix titles but not the whole Netflix app. */
    fun isPlayerOnly(managedAppsJson: String): Boolean = try {
        val apps = JSONArray(managedAppsJson)
        val ids = (0 until apps.length()).map(apps::getJSONObject)
            .filter { it.optString("packageName") == NetflixChildFilter.PACKAGE && it.optBoolean("showOnHomeScreen") }
            .map { it.optString("microAppId") }
        ids.isNotEmpty() && ids.none { it.isEmpty() }
    } catch (_: Exception) {
        false
    }

    fun parseInfo(html: String): Info? {
        val meta = META.findAll(html).associate { it.groupValues[1] to it.groupValues[2] }
        val name = meta["title"]?.removePrefix("Watch ")?.substringBeforeLast(" | Netflix")?.trim()
        if (name.isNullOrEmpty()) return null
        val poster = meta["image"]?.replace("&amp;", "&")
        return Info(name, poster?.takeIf { it.startsWith("https://") && host(it).endsWith(".nflxso.net") })
    }

    private fun host(url: String) = url.removePrefix("https://").substringBefore('/')

    /** Name from Netflix's public title page; blocking. */
    fun fetchInfo(id: String): Info? {
        require(TITLE_ID.matches(id))
        val page = StringBuilder()
        open("https://www.netflix.com/title/$id").inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(65_536)
            while (page.length < MAX_PAGE_CHARS) {
                val count = reader.read(buffer)
                if (count < 0) break
                page.append(buffer, 0, count)
            }
        }
        return parseInfo(page.toString())?.let {
            it.copy(name = Html.fromHtml(it.name, Html.FROM_HTML_MODE_LEGACY).toString())
        }
    }

    /** Square poster as a PNG data URI, downloaded once and then kept for offline use. */
    fun posterDataUri(context: Context, id: String): String? {
        if (!TITLE_ID.matches(id)) return null
        val file = File(File(context.filesDir, "netflix-posters").apply { mkdirs() }, "$id.png")
        if (!file.exists()) {
            val url = fetchInfo(id)?.posterUrl ?: return null
            val image = open(url).inputStream.use(BitmapFactory::decodeStream) ?: return null
            val side = minOf(image.width, image.height)
            val square = Bitmap.createBitmap(image, (image.width - side) / 2, (image.height - side) / 2, side, side)
            val png = ByteArrayOutputStream()
            Bitmap.createScaledBitmap(square, POSTER_PX, POSTER_PX, true).compress(Bitmap.CompressFormat.PNG, 100, png)
            val partial = File(file.path + ".tmp")
            partial.writeBytes(png.toByteArray())
            partial.renameTo(file)
        }
        return "data:image/png;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", "Mozilla/5.0")
    }
}
