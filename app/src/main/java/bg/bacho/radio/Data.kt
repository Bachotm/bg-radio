package bg.bacho.radio

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.extractor.metadata.icy.IcyInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// ---------------------------------------------------------------- Станция

data class Station(
    val id: String,
    val name: String,
    val url: String,
    val favicon: String = "",
    val tags: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url)
        .put("favicon", favicon).put("tags", tags)

    fun toMediaItem(): MediaItem {
        val uri = Uri.parse(url)
        return MediaItem.Builder()
            .setMediaId(id)
            .setUri(uri)
            // URI-то се пренася и тук, защото контролерът не винаги го праща към сесията
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(name)
                    .setStation(name)
                    .setArtworkUri(favicon.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setExtras(Bundle().apply { putString(EXTRA_STATION, toJson().toString()) })
                    .build()
            )
            .build()
    }

    companion object {
        const val EXTRA_STATION = "station_json"

        fun fromJson(o: JSONObject) = Station(
            id = o.getString("id"),
            name = o.getString("name"),
            url = o.getString("url"),
            favicon = o.optString("favicon"),
            tags = o.optString("tags"),
        )

        fun fromMediaItem(item: MediaItem?): Station? {
            val json = item?.mediaMetadata?.extras?.getString(EXTRA_STATION) ?: return null
            return runCatching { fromJson(JSONObject(json)) }.getOrNull()
        }

        fun listFromJson(s: String?): List<Station> {
            if (s.isNullOrBlank()) return emptyList()
            return runCatching {
                val a = JSONArray(s)
                (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        }

        fun listToJson(list: List<Station>): String =
            JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    }
}

// ---------------------------------------------------------------- Настройки

private val Context.dataStore by preferencesDataStore(name = "radio")

data class AppSettings(val autoplayBoot: Boolean = true, val autoplayOpen: Boolean = true)

class Prefs(context: Context) {
    private val ds = context.applicationContext.dataStore

    private object K {
        val FAVORITES = stringPreferencesKey("favorites")
        val LAST = stringPreferencesKey("last_station")
        val VOLUME = floatPreferencesKey("volume")
        val AUTOPLAY_BOOT = booleanPreferencesKey("autoplay_boot")
        val AUTOPLAY_OPEN = booleanPreferencesKey("autoplay_open")
        val CACHE = stringPreferencesKey("stations_cache")
    }

    val favorites: Flow<List<Station>> = ds.data.map { Station.listFromJson(it[K.FAVORITES]) }
    val cachedStations: Flow<List<Station>> = ds.data.map { Station.listFromJson(it[K.CACHE]) }
    val volume: Flow<Float> = ds.data.map { it[K.VOLUME] ?: 1f }
    val lastStation: Flow<Station?> = ds.data.map { p ->
        p[K.LAST]?.let { runCatching { Station.fromJson(JSONObject(it)) }.getOrNull() }
    }
    val settings: Flow<AppSettings> = ds.data.map {
        AppSettings(it[K.AUTOPLAY_BOOT] ?: true, it[K.AUTOPLAY_OPEN] ?: true)
    }

    suspend fun setLastStation(s: Station) {
        ds.edit { it[K.LAST] = s.toJson().toString() }
    }

    suspend fun setVolume(v: Float) {
        ds.edit { it[K.VOLUME] = v }
    }

    suspend fun setAutoplayBoot(v: Boolean) {
        ds.edit { it[K.AUTOPLAY_BOOT] = v }
    }

    suspend fun setAutoplayOpen(v: Boolean) {
        ds.edit { it[K.AUTOPLAY_OPEN] = v }
    }

    suspend fun setCache(list: List<Station>) {
        ds.edit { it[K.CACHE] = Station.listToJson(list) }
    }

    suspend fun toggleFavorite(s: Station) {
        ds.edit { p ->
            val list = Station.listFromJson(p[K.FAVORITES]).toMutableList()
            if (!list.removeAll { it.id == s.id }) list.add(s)
            p[K.FAVORITES] = Station.listToJson(list)
        }
    }

    suspend fun addFavorite(s: Station) {
        ds.edit { p ->
            val list = Station.listFromJson(p[K.FAVORITES]).filterNot { it.id == s.id } + s
            p[K.FAVORITES] = Station.listToJson(list)
        }
    }
}

// ---------------------------------------------------------------- Мрежа

object Http {
    fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 12000
        c.setRequestProperty("User-Agent", "BgRadio/1.0 (Android)")
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}

/** Списък с българските станции от отворената база radio-browser.info */
object RadioBrowser {
    private val servers = listOf("all", "de1", "de2", "nl1", "fi1", "at1")
        .map { "https://$it.api.radio-browser.info" }

    suspend fun bulgarianStations(): List<Station> = withContext(Dispatchers.IO) {
        var last: Exception? = null
        for (s in servers) {
            try {
                return@withContext parse(
                    Http.get("$s/json/stations/bycountrycodeexact/BG?hidebroken=true&order=clickcount&reverse=true&limit=1000")
                )
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("Няма връзка")
    }

    private fun parse(json: String): List<Station> {
        val arr = JSONArray(json)
        val names = HashSet<String>()
        val ids = HashSet<String>()
        val out = ArrayList<Station>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }.trim()
            val name = o.optString("name").trim()
            val id = o.optString("stationuuid").ifBlank { url }
            if (url.isBlank() || name.isBlank()) continue
            if (!names.add(name.lowercase()) || !ids.add(id)) continue
            out += Station(id, name, url, o.optString("favicon").trim(), o.optString("tags"))
        }
        return out
    }
}

// ---------------------------------------------------------------- Песен и обложка

object TrackInfo {
    private val streamTitle = Regex("StreamTitle='(.*?)';", RegexOption.DOT_MATCHES_ALL)

    /** Взема заглавието от ICY метаданните. Оправя кирилица, пратена в windows-1251. */
    fun fromIcy(info: IcyInfo): String? {
        val decoded = decode(info.rawMetadata)
        val t = streamTitle.find(decoded)?.groupValues?.get(1) ?: info.title
        return t?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun decode(raw: ByteArray): String {
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8.decode(ByteBuffer.wrap(raw)).toString()
        } catch (e: CharacterCodingException) {
            String(raw, Charset.forName("windows-1251"))
        }
    }

    /** "Изпълнител - Песен" -> (изпълнител, песен) */
    fun parse(raw: String): Pair<String?, String> {
        val t = raw.trim()
        val i = t.indexOf(" - ")
        return if (i > 0 && i < t.length - 3) t.substring(0, i).trim() to t.substring(i + 3).trim()
        else null to t
    }
}

object ArtworkFinder {
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 200
    }

    suspend fun find(artist: String, title: String): String? = withContext(Dispatchers.IO) {
        val key = "$artist|$title".lowercase()
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        val cleanTitle = title.replace(Regex("\\s*[(\\[].*?[)\\]]"), "").trim().ifBlank { title }
        val url = runCatching { itunes("$artist $cleanTitle") }.getOrNull()
            ?: runCatching { deezer(artist, cleanTitle) }.getOrNull()
        if (url != null) synchronized(cache) { cache[key] = url }
        url
    }

    private fun itunes(term: String): String? {
        val q = URLEncoder.encode(term, "UTF-8")
        val o = JSONObject(Http.get("https://itunes.apple.com/search?term=$q&media=music&entity=song&limit=1"))
        val arr = o.optJSONArray("results") ?: return null
        if (arr.length() == 0) return null
        val art = arr.getJSONObject(0).optString("artworkUrl100")
        return art.takeIf { it.isNotBlank() }?.replace("100x100bb", "600x600bb")
    }

    private fun deezer(artist: String, title: String): String? {
        val q = URLEncoder.encode("artist:\"$artist\" track:\"$title\"", "UTF-8")
        val o = JSONObject(Http.get("https://api.deezer.com/search?limit=1&q=$q"))
        val arr = o.optJSONArray("data") ?: return null
        if (arr.length() == 0) return null
        return arr.getJSONObject(0).optJSONObject("album")?.optString("cover_xl")?.takeIf { it.isNotBlank() }
    }
}
