package bg.bacho.radio

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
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
    val homepage: String = "",
    val bitrate: Int = 0,   // kbps, 0 = неизвестен
    val codec: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url)
        .put("favicon", favicon).put("tags", tags).put("homepage", homepage)
        .put("bitrate", bitrate).put("codec", codec)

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
            homepage = o.optString("homepage"),
            bitrate = o.optInt("bitrate"),
            codec = o.optString("codec"),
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
        val LOGOS = stringPreferencesKey("logos")
        val BITRATES = stringPreferencesKey("bitrates")
        val AUTOPLAY_BOOT = booleanPreferencesKey("autoplay_boot")
        val AUTOPLAY_OPEN = booleanPreferencesKey("autoplay_open")
        val CACHE = stringPreferencesKey("stations_cache")
    }

    val favorites: Flow<List<Station>> = ds.data.map { Station.listFromJson(it[K.FAVORITES]) }
    val cachedStations: Flow<List<Station>> = ds.data.map { Station.listFromJson(it[K.CACHE]) }
    /** id на станция -> адрес на лого ("" = търсено, но не е намерено) */
    val logos: Flow<Map<String, String>> = ds.data.map { parseMap(it[K.LOGOS]) }
    val lastStation: Flow<Station?> = ds.data.map { p ->
        p[K.LAST]?.let { runCatching { Station.fromJson(JSONObject(it)) }.getOrNull() }
    }
    /** id на станция -> реален битрейт (kbps), измерен при слушане */
    val bitrates: Flow<Map<String, Int>> = ds.data.map { p ->
        parseMap(p[K.BITRATES]).mapNotNull { (k, v) -> v.toIntOrNull()?.let { k to it } }.toMap()
    }

    suspend fun setBitrate(id: String, kbps: Int) {
        ds.edit { p ->
            val m = parseMap(p[K.BITRATES]).toMutableMap()
            if (m[id] == kbps.toString()) return@edit
            m[id] = kbps.toString()
            p[K.BITRATES] = JSONObject(m as Map<*, *>).toString()
        }
    }

    val settings: Flow<AppSettings> = ds.data.map {
        AppSettings(it[K.AUTOPLAY_BOOT] ?: true, it[K.AUTOPLAY_OPEN] ?: true)
    }

    suspend fun setLastStation(s: Station) {
        ds.edit { it[K.LAST] = s.toJson().toString() }
    }

    suspend fun setLogos(update: Map<String, String>) {
        if (update.isEmpty()) return
        ds.edit { p ->
            val m = parseMap(p[K.LOGOS]).toMutableMap()
            m.putAll(update)
            p[K.LOGOS] = JSONObject(m as Map<*, *>).toString()
        }
    }

    private fun parseMap(s: String?): Map<String, String> {
        if (s.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(s)
            o.keys().asSequence().associateWith { o.optString(it) }
        }.getOrDefault(emptyMap())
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
    class Response(val body: String, val finalUrl: String)

    fun get(url: String, maxBytes: Int = Int.MAX_VALUE): String = fetch(url, maxBytes).body

    /** GET със следване на пренасочвания (вкл. http -> https) и ограничение на размера. */
    fun fetch(url: String, maxBytes: Int = Int.MAX_VALUE): Response {
        var current = url
        repeat(6) {
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000
            c.readTimeout = 12000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) BgRadio/1.1")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw IOException("Пренасочване без адрес")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val bytes = c.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (out.size() < maxBytes) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                return Response(String(bytes, Charsets.UTF_8), current)
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Твърде много пренасочвания")
    }
}

/** Търси лого на станция по сайта ѝ: apple-touch-icon / icon от HTML, после Google favicons. */
object LogoFinder {
    private val linkTag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val relAttr = Regex("rel\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val hrefAttr = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val sizesAttr = Regex("sizes\\s*=\\s*[\"'](\\d+)x\\d+", RegexOption.IGNORE_CASE)

    suspend fun find(homepage: String): String? = withContext(Dispatchers.IO) {
        val home = homepage.trim()
        if (!home.startsWith("http")) return@withContext null
        val (htmlIcon, size) = runCatching { fromHtml(home) }.getOrNull() ?: (null to 0)
        if (htmlIcon != null && size >= 64) return@withContext htmlIcon
        runCatching { google(home) }.getOrNull() ?: htmlIcon
    }

    private fun fromHtml(home: String): Pair<String?, Int> {
        val page = Http.fetch(home, 300_000)
        var best: String? = null
        var bestScore = -1
        var bestSize = 0
        for (m in linkTag.findAll(page.body)) {
            val tag = m.value
            val rel = relAttr.find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
            val href = hrefAttr.find(tag)?.groupValues?.get(1)?.trim() ?: continue
            if (href.startsWith("data:") || href.substringBefore('?').endsWith(".svg", true)) continue
            val size = sizesAttr.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val score = when {
                "apple-touch-icon" in rel -> 10_000 + size
                "icon" in rel -> size
                else -> continue
            }
            if (score > bestScore) {
                bestScore = score
                bestSize = if ("apple-touch-icon" in rel) maxOf(size, 120) else size
                best = runCatching { URL(URL(page.finalUrl), href).toString() }.getOrNull()
            }
        }
        return best to bestSize
    }

    private fun google(home: String): String {
        val host = URL(home).host
        val u = "https://www.google.com/s2/favicons?domain=$host&sz=128"
        Http.get(u, 1) // хвърля грешка (404), ако Google няма икона
        return u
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
            out += Station(
                id, name, url, o.optString("favicon").trim(), o.optString("tags"),
                o.optString("homepage").trim(), o.optInt("bitrate"), o.optString("codec").trim(),
            )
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
        val t = raw.trim().trimEnd('-', ' ').trimStart('-', ' ')
        val i = t.indexOf(" - ")
        return if (i > 0 && i < t.length - 3) t.substring(0, i).trim() to t.substring(i + 3).trim()
        else null to t
    }
}

object ArtworkFinder {
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 200
    }

    /**
     * Търси обложка последователно: iTunes (US и BG), Deezer, MusicBrainz/Cover Art Archive.
     * Ако песента я няма никъде – снимка на изпълнителя от Deezer.
     */
    suspend fun find(artist: String, title: String): String? = withContext(Dispatchers.IO) {
        val key = "$artist|$title".lowercase()
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        val a = artist.trim()
        val t = title.replace(Regex("\\s*[(\\[].*?[)\\]]"), "").trim().ifBlank { title }
        val attempts: List<() -> String?> = listOf(
            { itunes("$a $t", "US") },
            { itunes("$a $t", "BG") },
            { deezer("artist:\"$a\" track:\"$t\"") },
            { deezer("$a $t") },
            { musicBrainz(a, t) },
            { deezerArtist(a) },
        )
        var url: String? = null
        for (attempt in attempts) {
            url = runCatching { attempt() }.getOrNull()
            if (url != null) break
        }
        if (url != null) synchronized(cache) { cache[key] = url }
        url
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Заглавие без " - " (често е само изпълнител). Връща снимка на изпълнителя
     * само ако името съвпада точно (вкл. кирилица <-> латиница), за да няма грешни снимки.
     */
    suspend fun findArtistOnly(name: String): String? = withContext(Dispatchers.IO) {
        val key = "artist-only|" + name.lowercase()
        synchronized(cache) { cache[key] }?.let { return@withContext it }
        var url: String? = null
        for (candidate in artistCandidates(name)) {
            url = artistPicture(candidate)
            if (url != null) break
        }
        if (url != null) synchronized(cache) { cache[key] = url }
        url
    }

    /** "David Guetta & Bebe Rexha" -> ["David Guetta & Bebe Rexha", "David Guetta", "Bebe Rexha"] */
    private fun artistCandidates(name: String): List<String> {
        val parts = name.split(Regex("\\s*(?:&|,|/|\\+|\\bfeat\\.?|\\bft\\.?|\\bfeaturing\\b|\\bvs\\.?|\\bx\\b|(?<=\\s)и(?=\\s)|\\band\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }.filter { it.length >= 2 }
        return (listOf(name.trim()) + parts).distinct()
    }

    private fun artistPicture(name: String): String? {
        val target = loose(name)
        if (target.length < 3) return null
        val queries = listOf(name.trim(), translit(name.trim())).distinct()
        var url: String? = null
        // 1) снимка на изпълнителя
        for (q in queries) {
            url = runCatching {
                val o = JSONObject(Http.get("https://api.deezer.com/search/artist?limit=10&q=${enc(q)}"))
                val arr = o.optJSONArray("data") ?: return@runCatching null
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { loose(it.optString("name")) == target }
                    .maxByOrNull { it.optInt("nb_fan") }
                    ?.optString("picture_xl")
                    ?.takeIf { it.isNotBlank() && !it.contains("/artist//") }
            }.getOrNull()
            if (url != null) break
        }
        // 2) обложка на най-популярна песен на изпълнителя
        if (url == null) for (q in queries) {
            url = runCatching {
                val o = JSONObject(Http.get("https://api.deezer.com/search?limit=10&q=${enc(q)}"))
                val arr = o.optJSONArray("data") ?: return@runCatching null
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { loose(it.optJSONObject("artist")?.optString("name").orEmpty()) == target }
                    ?.optJSONObject("album")?.optString("cover_xl")
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
            if (url != null) break
        }
        return url
    }

    private val bg = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "sht", 'ъ' to "a", 'ь' to "y", 'ю' to "yu", 'я' to "ya",
    )

    private fun translit(s: String): String = buildString {
        for (ch in s) {
            val lower = ch.lowercaseChar()
            val t = bg[lower]
            if (t == null) append(ch)
            else append(if (ch.isUpperCase()) t.replaceFirstChar { it.uppercaseChar() } else t)
        }
    }

    /**
     * Груб "фонетичен" ключ, за да съвпадат различни изписвания:
     * Джордан = Dzhordan = Jordan, Цветелина = Tsvetelina = Cvetelina, Христо = Hristo = Khristo.
     */
    private fun loose(s: String): String = translit(s.lowercase())
        .lowercase()
        .replace(Regex("[^a-z0-9]"), "")
        .replace("dzh", "j").replace("dj", "j").replace("zh", "j")
        .replace("kh", "h").replace("ts", "c").replace("tz", "c")
        .replace("sht", "st").replace("sh", "s").replace("ch", "c")
        .replace("yu", "u").replace("iu", "u").replace("ya", "a").replace("ia", "a")
        .replace("y", "i").replace("w", "v")

    private fun itunes(term: String, country: String): String? {
        val o = JSONObject(Http.get("https://itunes.apple.com/search?term=${enc(term)}&media=music&entity=song&limit=1&country=$country"))
        val arr = o.optJSONArray("results") ?: return null
        if (arr.length() == 0) return null
        val art = arr.getJSONObject(0).optString("artworkUrl100")
        return art.takeIf { it.isNotBlank() }?.replace("100x100bb", "600x600bb")
    }

    private fun deezer(q: String): String? {
        val o = JSONObject(Http.get("https://api.deezer.com/search?limit=1&q=${enc(q)}"))
        val arr = o.optJSONArray("data") ?: return null
        if (arr.length() == 0) return null
        return arr.getJSONObject(0).optJSONObject("album")?.optString("cover_xl")?.takeIf { it.isNotBlank() }
    }

    private fun deezerArtist(artist: String): String? {
        val o = JSONObject(Http.get("https://api.deezer.com/search/artist?limit=1&q=${enc(artist)}"))
        val arr = o.optJSONArray("data") ?: return null
        if (arr.length() == 0) return null
        val pic = arr.getJSONObject(0).optString("picture_xl")
        // Deezer връща празна сива картинка, когато няма снимка ("/artist//")
        return pic.takeIf { it.isNotBlank() && !it.contains("/artist//") }
    }

    private fun musicBrainz(artist: String, title: String): String? {
        val q = enc("artist:\"$artist\" AND recording:\"$title\"")
        val o = JSONObject(Http.get("https://musicbrainz.org/ws/2/recording?query=$q&fmt=json&limit=3"))
        val recs = o.optJSONArray("recordings") ?: return null
        for (i in 0 until recs.length()) {
            val rels = recs.getJSONObject(i).optJSONArray("releases") ?: continue
            for (j in 0 until minOf(rels.length(), 3)) {
                val id = rels.getJSONObject(j).optString("id").takeIf { it.isNotBlank() } ?: continue
                val url = "https://coverartarchive.org/release/$id/front-500"
                if (runCatching { Http.get(url, 1) }.isSuccess) return url
            }
        }
        return null
    }
}
