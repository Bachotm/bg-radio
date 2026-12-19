package bg.bacho.radio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.LaunchedEffect
import kotlin.math.roundToInt
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest

class MainActivity : ComponentActivity() {

    private val vm: RadioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) vm.autoplay(fromBoot = intent.getBooleanExtra(EXTRA_BOOT, false))
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF66BB6A),
                    onPrimary = Color(0xFF0B2E0F),
                    secondary = Color(0xFFEF5350),
                    background = Color(0xFF121212),
                    surface = Color(0xFF121212),
                )
            ) { RadioScreen(vm) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_BOOT, false)) vm.autoplay(fromBoot = true)
    }

    companion object {
        const val EXTRA_BOOT = "from_boot"
    }
}

// ================================================================ Екран

@Composable
fun RadioScreen(vm: RadioViewModel) {
    val np by vm.nowPlaying.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val all by vm.allStations.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val volume by vm.volume.collectAsState()
    val settings by vm.settings.collectAsState()
    val logos by vm.logos.collectAsState()
    val bitrates by vm.bitrates.collectAsState()
    val byId = remember(all) { all.associateBy { it.id } }
    val message by vm.message.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    var logoFor by remember { mutableStateOf<Station?>(null) }
    val context = LocalContext.current

    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.clearMessage()
        }
    }

    fun logoOf(st: Station) = logos[st.id]?.takeIf { it.isNotBlank() } ?: st.favicon.takeIf { it.isNotBlank() }
    val artwork = np.artwork ?: np.station?.let { logoOf(it) }

    // реален битрейт (измерен) > от radio-browser > от записа в любими
    fun qualityOf(st: Station): Quality {
        val listed = byId[st.id]
        val kbps = bitrates[st.id] ?: listed?.bitrate?.takeIf { it > 0 } ?: st.bitrate
        val codec = listed?.codec?.ifBlank { null } ?: st.codec
        return Quality(kbps, codec)
    }

    val favIds = favorites.map { it.id }.toSet()
    val isFav = np.station?.id in favIds

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight
            val player: @Composable (Modifier) -> Unit = { mod ->
                NowPlayingPane(
                    np = np, artwork = artwork, quality = np.station?.let { qualityOf(it) },
                    volume = volume, maxVolume = vm.maxVolume,
                    isFav = isFav, landscape = landscape,
                    onToggle = vm::togglePlay,
                    onVolume = vm::setVolume,
                    onFav = { np.station?.let(vm::toggleFavorite) },
                    onSettings = { showSettings = true },
                    modifier = mod,
                )
            }
            val list: @Composable (Modifier) -> Unit = { mod ->
                StationsPane(
                    favorites = favorites, all = all, favIds = favIds,
                    currentId = np.station?.id, loading = loading, error = error,
                    logoOf = ::logoOf,
                    qualityOf = ::qualityOf,
                    onPlay = vm::play, onFav = vm::toggleFavorite, onReload = vm::loadStations,
                    onLongPress = { logoFor = it },
                    modifier = mod,
                )
            }
            if (landscape) {
                // напр. мултимедия в кола
                Row(Modifier.fillMaxSize()) {
                    player(Modifier.weight(1f).fillMaxHeight())
                    list(Modifier.weight(1.2f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    player(Modifier.fillMaxWidth())
                    list(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }

    logoFor?.let { st ->
        LogoDialog(
            station = st,
            logo = logoOf(st),
            onUrl = { vm.setLogoUrl(st, it) },
            onPicked = { vm.setLogoFromUri(st, it) },
            onAuto = { vm.findLogoNow(st) },
            onDismiss = { logoFor = null },
        )
    }

    if (showSettings) {
        SettingsDialog(
            settings = settings,
            onBoot = vm::setAutoplayBoot,
            onOpen = vm::setAutoplayOpen,
            onAdd = vm::addCustom,
            onDismiss = { showSettings = false },
        )
    }
}

// ================================================================ Сега свири

@Composable
fun NowPlayingPane(
    np: NowPlaying,
    artwork: String?,
    quality: Quality?,
    volume: Int,
    maxVolume: Int,
    isFav: Boolean,
    landscape: Boolean,
    onToggle: () -> Unit,
    onVolume: (Int) -> Unit,
    onFav: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .background(Brush.verticalGradient(listOf(Color(0xFF1B3A1E), MaterialTheme.colorScheme.background)))
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                np.station?.name ?: "BG Радио",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (quality != null) {
                Spacer(Modifier.width(10.dp))
                QualityBadge(quality)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Настройки") }
        }

        if (landscape) {
            // Обложката заема свободната височина, под нея изпълнител и песен,
            // а най-долу бутоните и звукът на един ред (за мултимедия в кола)
            Cover(artwork, Modifier.weight(1f).aspectRatio(1f, matchHeightConstraintsFirst = true))
            Spacer(Modifier.height(6.dp))
            TrackText(np)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FavButton(np, isFav, onFav)
                PlayButton(np, onToggle, 56)
                Spacer(Modifier.width(8.dp))
                VolumeSlider(volume, maxVolume, onVolume, Modifier.weight(1f))
            }
        } else {
            Cover(
                artwork,
                Modifier.widthIn(max = 260.dp).fillMaxWidth(0.62f).aspectRatio(1f),
            )
            Spacer(Modifier.height(10.dp))
            TrackText(np)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                FavButton(np, isFav, onFav)
                PlayButton(np, onToggle, 64)
                Spacer(Modifier.width(48.dp))
            }
            VolumeSlider(volume, maxVolume, onVolume, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Cover(artwork: String?, modifier: Modifier) {
    val context = LocalContext.current
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Radio, null, Modifier.size(64.dp), tint = Color.Gray)
        if (artwork != null) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(artwork).crossfade(600).build(),
                contentDescription = "Обложка",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Два реда: изпълнител отгоре, песен отдолу. */
@Composable
private fun TrackText(np: NowPlaying) {
    val top: String
    val bottom: String?
    when {
        np.artist != null -> { top = np.artist; bottom = np.title }
        np.title != null -> { top = np.title; bottom = null }
        np.station == null -> { top = "Изберете станция"; bottom = null }
        else -> { top = np.station.name; bottom = null }
    }
    Text(
        top,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        bottom ?: "",
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
    if (np.hasError) {
        Text(
            "Няма връзка със станцията – опитвам отново…",
            color = MaterialTheme.colorScheme.secondary,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun FavButton(np: NowPlaying, isFav: Boolean, onFav: () -> Unit) {
    IconButton(onClick = onFav, enabled = np.station != null) {
        Icon(
            if (isFav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = "Любима",
            tint = if (isFav) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PlayButton(np: NowPlaying, onToggle: () -> Unit, sizeDp: Int) {
    FilledIconButton(onClick = onToggle, modifier = Modifier.size(sizeDp.dp)) {
        when {
            np.isBuffering -> CircularProgressIndicator(
                Modifier.size((sizeDp / 2).dp), strokeWidth = 3.dp, color = MaterialTheme.colorScheme.onPrimary,
            )
            np.isPlaying -> Icon(Icons.Filled.Stop, "Спри", Modifier.size((sizeDp * 0.55f).dp))
            else -> Icon(Icons.Filled.PlayArrow, "Пусни", Modifier.size((sizeDp * 0.55f).dp))
        }
    }
}

@Composable
private fun VolumeSlider(volume: Int, maxVolume: Int, onVolume: (Int) -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.VolumeDown, null)
        Slider(
            value = volume.toFloat(),
            onValueChange = { onVolume(it.roundToInt()) },
            valueRange = 0f..maxVolume.coerceAtLeast(1).toFloat(),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Icon(Icons.AutoMirrored.Filled.VolumeUp, null)
    }
}

// ================================================================ Списъци

@Composable
fun StationsPane(
    favorites: List<Station>,
    all: List<Station>,
    favIds: Set<String>,
    currentId: String?,
    loading: Boolean,
    error: String?,
    logoOf: (Station) -> String?,
    qualityOf: (Station) -> Quality,
    onPlay: (Station) -> Unit,
    onFav: (Station) -> Unit,
    onReload: () -> Unit,
    onLongPress: (Station) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }

    Column(modifier) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Любими (${favorites.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Всички (${all.size})") })
        }
        if (tab == 0) {
            if (favorites.isEmpty()) {
                Text(
                    "Още нямате любими станции.\nНатиснете ♡ до станция в „Всички“.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            } else {
                StationList(favorites, favIds, currentId, logoOf, qualityOf, onPlay, onFav, onLongPress)
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, top = 8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Търси станция или стил…") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onReload, enabled = !loading) { Icon(Icons.Filled.Refresh, "Обнови") }
            }
            if (loading && all.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            if (error != null && all.isEmpty()) {
                Text(error, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(16.dp))
            }
            val q = query.trim()
            val filtered = if (q.isEmpty()) all else all.filter {
                it.name.contains(q, ignoreCase = true) || it.tags.contains(q, ignoreCase = true)
            }
            StationList(filtered, favIds, currentId, logoOf, qualityOf, onPlay, onFav, onLongPress)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StationList(
    stations: List<Station>,
    favIds: Set<String>,
    currentId: String?,
    logoOf: (Station) -> String?,
    qualityOf: (Station) -> Quality,
    onPlay: (Station) -> Unit,
    onFav: (Station) -> Unit,
    onLongPress: (Station) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(stations.distinctBy { it.id }, key = { it.id }) { st ->
            val current = st.id == currentId
            val fav = st.id in favIds
            Row(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(onClick = { onPlay(st) }, onLongClick = { onLongPress(st) })
                    .background(if (current) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else Color.Transparent)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Radio, null, tint = Color.Gray)
                    val logo = logoOf(st)
                    if (logo != null) {
                        AsyncImage(model = logo, contentDescription = null,
                            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        st.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    if (st.tags.isNotBlank()) {
                        Text(
                            st.tags.replace(",", ", "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                QualityBadge(qualityOf(st), vertical = true)
                IconButton(onClick = { onFav(st) }) {
                    Icon(
                        if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = "Любима",
                        tint = if (fav) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ================================================================ Настройки

@Composable
fun SettingsDialog(
    settings: AppSettings,
    onBoot: (Boolean) -> Unit,
    onOpen: (Boolean) -> Unit,
    onAdd: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var overlayGranted by remember { mutableStateOf(canDrawOverlays(context)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Затвори") } },
        title = { Text("Настройки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SwitchRow("Пускане на последната станция при стартиране на устройството", settings.autoplayBoot, onBoot)
                SwitchRow("Пускане на последната станция при отваряне на приложението", settings.autoplayOpen, onOpen)

                if (Build.VERSION.SDK_INT >= 35 && settings.autoplayBoot) {
                    Text(
                        "На Android 15+ пускането след рестарт изисква разрешение „Показване върху други приложения“.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
                            )
                            overlayGranted = canDrawOverlays(context)
                        },
                        enabled = !overlayGranted,
                    ) { Text(if (overlayGranted) "Разрешението е дадено ✓" else "Дай разрешение") }
                }

                Text(
                    "Съвет: задръжте пръст върху станция, за да ѝ зададете лого.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("Добави станция ръчно", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(name, { name = it }, label = { Text("Име") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(url, { url = it }, label = { Text("Адрес на потока (http…)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onAdd(name, url); name = ""; url = "" },
                    enabled = name.isNotBlank() && url.trim().startsWith("http"),
                ) { Text("Добави в любими") }
            }
        },
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun canDrawOverlays(context: Context) = Settings.canDrawOverlays(context)

@Composable
fun LogoDialog(
    station: Station,
    logo: String?,
    onUrl: (String) -> Unit,
    onPicked: (Uri) -> Unit,
    onAuto: () -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onPicked(uri)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } },
        title = { Text("Лого – ${station.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(logo, Modifier.size(96.dp))
                Spacer(Modifier.height(12.dp))
                Button(onClick = { pick.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Избери снимка от телефона")
                }
                TextButton(onClick = onAuto, modifier = Modifier.fillMaxWidth()) {
                    Text("Търси автоматично в сайта на станцията")
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedTextField(
                    url, { url = it }, label = { Text("или адрес на картинка (https…)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = { onUrl(url); url = "" },
                    enabled = url.trim().startsWith("http"),
                ) { Text("Използвай адреса") }
            }
        },
    )
}

// ================================================================ Качество

data class Quality(val kbps: Int, val codec: String) {
    /** 0 = неизвестно, 1..4 чертички. AAC/Opus/OGG звучат по-добре при същия битрейт. */
    val level: Int
        get() {
            if (kbps <= 0) return 0
            val c = codec.uppercase()
            val eff = if ("AAC" in c || "OPUS" in c || "OGG" in c) kbps * 3 / 2 else kbps
            return when {
                eff < 64 -> 1
                eff < 112 -> 2
                eff < 192 -> 3
                else -> 4
            }
        }

    val label: String
        get() = if (kbps <= 0) "?" else "$kbps kbps"
}

@Composable
fun QualityBadge(q: Quality, vertical: Boolean = false) {
    val codec = q.codec.uppercase().replace("AAC+", "AAC+").takeIf { it.isNotBlank() && it != "UNKNOWN" }
    val text = if (codec != null && q.kbps > 0) "${q.label} $codec" else q.label
    if (vertical) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp)) {
            SignalBars(q.level)
            Text(
                text, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SignalBars(q.level)
            Spacer(Modifier.width(4.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Чертички като за обхвата на мобилната мрежа. */
@Composable
fun SignalBars(level: Int, modifier: Modifier = Modifier.size(width = 22.dp, height = 16.dp)) {
    val active = when (level) {
        1 -> Color(0xFFEF5350)
        2 -> Color(0xFFFFCA28)
        else -> MaterialTheme.colorScheme.primary
    }
    val inactive = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    Canvas(modifier) {
        val n = 4
        val gap = size.width * 0.1f
        val w = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = size.height * (i + 1) / n
            drawRoundRect(
                color = if (i < level) active else inactive,
                topLeft = Offset(i * (w + gap), size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(w * 0.3f),
            )
        }
    }
}
