package bg.bacho.radio

import android.app.Application
import android.content.ComponentName
import android.database.ContentObserver
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import java.util.UUID

data class NowPlaying(
    val station: Station? = null,
    val title: String? = null,
    val artist: String? = null,
    val artwork: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasError: Boolean = false,
)

class RadioViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private val connected = CompletableDeferred<MediaController>()
    private var controller: MediaController? = null

    val nowPlaying = MutableStateFlow(NowPlaying())
    val allStations = MutableStateFlow<List<Station>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    // системна сила на звука (STREAM_MUSIC)
    private val audio = app.getSystemService(AudioManager::class.java)
    val maxVolume: Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val volume = MutableStateFlow(audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    private val volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            volume.value = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        }
    }

    val message = MutableStateFlow<String?>(null)
    private var logoJob: Job? = null

    val favorites: StateFlow<List<Station>> =
        prefs.favorites.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings: StateFlow<AppSettings> =
        prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val bitrates: StateFlow<Map<String, Int>> =
        prefs.bitrates.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val logos: StateFlow<Map<String, String>> =
        prefs.logos.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver)
        viewModelScope.launch {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            val c = MediaController.Builder(app, token).buildAsync().await()
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = update(player)
            })
            update(c)
            controller = c
            connected.complete(c)
        }
        loadStations()
    }

    override fun onCleared() {
        app().contentResolver.unregisterContentObserver(volumeObserver)
        controller?.release()
    }

    private fun update(p: Player) {
        val item = p.currentMediaItem
        val station = Station.fromMediaItem(item)
        val md = p.mediaMetadata
        val raw = md.title?.toString() ?: item?.mediaMetadata?.title?.toString()
        val (parsedArtist, parsedTitle) = raw?.let { TrackInfo.parse(it) } ?: (null to null)
        val artist = md.artist?.toString() ?: item?.mediaMetadata?.artist?.toString() ?: parsedArtist
        val title = (if (parsedArtist != null) parsedTitle else raw)
            ?.takeUnless { station != null && it.equals(station.name, ignoreCase = true) }
            ?.takeUnless { artist != null && it.equals(artist, ignoreCase = true) }
        nowPlaying.value = NowPlaying(
            station = station,
            title = title,
            artist = artist,
            artwork = (md.artworkUri ?: item?.mediaMetadata?.artworkUri)?.toString()
                ?: station?.favicon?.takeIf { it.isNotBlank() },
            isPlaying = p.isPlaying,
            isBuffering = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
            hasError = p.playerError != null,
        )
    }

    fun loadStations() {
        viewModelScope.launch {
            if (allStations.value.isEmpty()) allStations.value = prefs.cachedStations.first()
            loading.value = true
            error.value = null
            try {
                val list = RadioBrowser.bulgarianStations()
                allStations.value = list
                prefs.setCache(list)
                findMissingLogos(list)
            } catch (e: Exception) {
                error.value = "Списъкът не се зареди: ${e.message ?: "няма връзка"}"
            } finally {
                loading.value = false
            }
        }
    }

    fun play(station: Station) {
        viewModelScope.launch {
            val st = withLogo(station)
            prefs.setLastStation(st)
            val c = connected.await()
            c.setMediaItem(st.toMediaItem())
            c.prepare()
            c.play()
        }
    }

    fun togglePlay() {
        viewModelScope.launch {
            val c = connected.await()
            when {
                c.playWhenReady && c.playbackState != Player.STATE_IDLE -> c.stop()
                c.mediaItemCount > 0 -> {
                    // при живо радио започваме отначало, а не от стария буфер
                    c.seekToDefaultPosition()
                    c.prepare()
                    c.play()
                }
                else -> prefs.lastStation.first()?.let { play(it) }
            }
        }
    }

    /** Пуска последната станция при отваряне на приложението или след рестарт (Android 15+). */
    fun autoplay(fromBoot: Boolean) {
        viewModelScope.launch {
            val s = prefs.settings.first()
            if (!(if (fromBoot) s.autoplayBoot else s.autoplayOpen)) return@launch
            val st = prefs.lastStation.first() ?: return@launch
            val c = connected.await()
            if (c.playWhenReady && c.playbackState != Player.STATE_IDLE) return@launch
            play(st)
        }
    }

    fun setVolume(v: Int) {
        volume.value = v
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
    }

    // ------------------------------------------------------------ Лога

    private fun app() = getApplication<Application>()

    fun logoOf(st: Station): String = logos.value[st.id]?.takeIf { it.isNotBlank() } ?: st.favicon

    private fun withLogo(st: Station) = st.copy(favicon = logoOf(st))

    /** Търси лога във фонов режим за станциите без такова (веднъж за всяка). */
    private fun findMissingLogos(list: List<Station>) {
        logoJob?.cancel()
        logoJob = viewModelScope.launch {
            val known = prefs.logos.first()
            val todo = (favorites.value + list)
                .filter { it.favicon.isBlank() && it.homepage.isNotBlank() && it.id !in known }
                .distinctBy { it.id }
            val sem = Semaphore(4)
            for (chunk in todo.chunked(12)) {
                val found = chunk.map { st ->
                    async { sem.withPermit { st.id to (LogoFinder.find(st.homepage) ?: "") } }
                }.awaitAll()
                prefs.setLogos(found.toMap())
            }
        }
    }

    fun setLogoUrl(st: Station, url: String) {
        viewModelScope.launch { prefs.setLogos(mapOf(st.id to url.trim())) }
    }

    fun setLogoFromUri(st: Station, uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val safe = st.id.replace(Regex("[^A-Za-z0-9-]"), "_")
                    val dir = File(app().filesDir, "logos").apply { mkdirs() }
                    dir.listFiles()?.filter { it.name.startsWith(safe + "_") }?.forEach { it.delete() }
                    val f = File(dir, "${safe}_${System.currentTimeMillis()}.img")
                    app().contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                    f
                }.getOrNull()
            }
            if (file == null) message.value = "Снимката не може да се зареди"
            else prefs.setLogos(mapOf(st.id to Uri.fromFile(file).toString()))
        }
    }

    fun findLogoNow(st: Station) {
        viewModelScope.launch {
            if (st.homepage.isBlank()) {
                message.value = "Станцията няма посочен сайт – задайте лого ръчно"
                return@launch
            }
            message.value = "Търся лого…"
            val logo = LogoFinder.find(st.homepage)
            if (logo == null) message.value = "Не намерих лого на ${st.homepage}"
            else {
                prefs.setLogos(mapOf(st.id to logo))
                message.value = "Логото е намерено"
            }
        }
    }

    fun clearMessage() {
        message.value = null
    }

    fun toggleFavorite(s: Station) {
        viewModelScope.launch { prefs.toggleFavorite(s) }
    }

    fun addCustom(name: String, url: String) {
        val st = Station("custom-" + UUID.randomUUID(), name.trim(), url.trim())
        viewModelScope.launch { prefs.addFavorite(st) }
    }

    fun setAutoplayBoot(v: Boolean) {
        viewModelScope.launch { prefs.setAutoplayBoot(v) }
    }

    fun setAutoplayOpen(v: Boolean) {
        viewModelScope.launch { prefs.setAutoplayOpen(v) }
    }
}
