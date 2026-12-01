package com.adm.download

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.adm.download.engine.Download
import com.adm.download.engine.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** A link shared to the app (or opened with it): the add sheet shows it. */
    private var shared by mutableStateOf<String?>(null)

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
            if (got[Manifest.permission.WRITE_EXTERNAL_STORAGE] == false) {
                Toast.makeText(this, L.t("storage_needed"), Toast.LENGTH_LONG).show()
            }
        }

    private var folderDone: ((android.net.Uri?) -> Unit)? = null
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        folderDone?.invoke(uri)
        folderDone = null
    }
    private var torrentDone: ((android.net.Uri?) -> Unit)? = null
    private val pickTorrent = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        torrentDone?.invoke(uri)
        torrentDone = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Torrents.launch = { done ->
            torrentDone = done
            try {
                pickTorrent.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
            } catch (_: Exception) {
                torrentDone = null
            }
        }
        Folders.launch = { done ->
            folderDone = done
            try {
                pickFolder.launch(null)
            } catch (_: Exception) {
                folderDone = null
            }
        }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        askWhatIsNeeded()
        shared = linkOf(intent)
        setContent {
            AdmTheme {
                Shell(shared = shared, onSharedTaken = { shared = null })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visible = true
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    companion object {
        /** The app is on the screen (the updater may show Android's question). */
        @Volatile
        var visible = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        linkOf(intent)?.let { shared = it }
    }

    private fun linkOf(i: Intent?): String? {
        val data = i?.data
        @Suppress("DEPRECATION")
        val stream = i?.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        return when (i?.action) {
            Intent.ACTION_SEND -> if (stream != null) Torrents.copy(this, stream) else Files.findLink(i.getStringExtra(Intent.EXTRA_TEXT))
            Intent.ACTION_VIEW -> if (data != null && (data.scheme == "content" || data.scheme == "file")) Torrents.copy(this, data) else i.dataString
            else -> null
        }
    }

    private fun askWhatIsNeeded() {
        val want = mutableListOf<String>()
        if (Build.VERSION.SDK_INT <= 28) want += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) askPermissions.launch(missing.toTypedArray())
    }
}

private enum class Page(val icon: ImageVector, val label: String) {
    Downloads(AdmIcons.Download, "nav_downloads"),
    Browser(AdmIcons.Globe, "nav_browser"),
    Torrent(AdmIcons.Magnet, "nav_torrent"),
    Settings(AdmIcons.Settings, "nav_settings"),
}

/**
 * A link the add sheet opens with: whether it came from the clipboard, and
 * what the browser knows of it.
 */
data class Adding(
    val link: String,
    val fromClipboard: Boolean,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
    val fileName: String? = null,
    val size: Long? = null,
    val dialog: Boolean = false,
    val videoPage: Boolean = false,
    val locked: Boolean = false,
    val media: List<Media> = emptyList(),
)

@Composable
private fun Shell(shared: String?, onSharedTaken: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    var page by remember { mutableStateOf(Page.Downloads) }
    var list by remember { mutableStateOf(emptyList<Download>()) }
    var adding by remember { mutableStateOf<Adding?>(null) }
    var shield by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val activity = LocalContext.current as ComponentActivity
    val browser = remember { Browser(activity) { adding = it } }
    DisposableEffect(Unit) { onDispose { browser.destroy() } }
    LaunchedEffect(Unit) { Updater.startAuto(ctx) }
    LaunchedEffect(page) { if (page == Page.Browser) browser.resume() else browser.pause() }

    LaunchedEffect(Unit) {
        while (true) {
            list = Download.parseList(Engine.list())
            delay(500)
        }
    }
    LaunchedEffect(shared) {
        if (shared != null) {
            adding = Adding(shared, false, locked = true)
            page = Page.Downloads
            onSharedTaken()
        }
    }
    AdmApp.engineError?.let { err ->
        LaunchedEffect(err) {
            Toast.makeText(ctx, L.t("engine_error", err), Toast.LENGTH_LONG).show()
        }
    }
    BackHandler(enabled = page != Page.Downloads && !shield && !about) { page = Page.Downloads }
    BackHandler(enabled = browser.fullscreen != null) { browser.exitFullscreen() }

    val activeCount = list.count { it.running || it.queued }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.page)) {
            UpdateBanner()
            Box(Modifier.weight(1f)) {
                when {
                    shield -> ShieldSettings(onBack = { shield = false })
                    about -> AboutScreen(onBack = { about = false })
                    page == Page.Downloads -> DownloadsScreen(
                        list = list,
                        torrentsOnly = false,
                        onOpenBrowser = { page = Page.Browser },
                        onAddClick = {
                            val clip = clipboardLink(ctx)
                            adding = Adding(clip ?: "", clip != null)
                        },
                        onSettings = { page = Page.Settings },
                    )
                    page == Page.Torrent -> DownloadsScreen(
                        list = list,
                        torrentsOnly = true,
                        onOpenBrowser = { page = Page.Browser },
                        onAddClick = {
                            val clip = clipboardLink(ctx)
                            adding = Adding(clip ?: "", clip != null)
                        },
                        onSettings = { page = Page.Settings },
                    )
                    page == Page.Browser -> BrowserScreen(
                        b = browser,
                        onShieldSettings = { shield = true },
                        onAdd = { adding = it },
                    )
                    else -> SettingsScreen(onShield = { shield = true }, onAbout = { about = true })
                }
                if (!shield && !about && (page == Page.Downloads || page == Page.Torrent)) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(20.dp)
                            .size(60.dp)
                            .shadow(12.dp, RoundedCornerShape(18.dp), ambientColor = c.violet, spotColor = c.violet)
                            .clip(RoundedCornerShape(18.dp))
                            .background(c.gradient)
                            .clickable {
                                val clip = clipboardLink(ctx)
                                adding = Adding(clip ?: "", clip != null)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AdmIcon(AdmIcons.Plus, Color.White, size = 28.dp, contentDescription = L.t("new_dl"))
                    }
                }
            }
            if (browser.fullscreen == null) {
                BottomBar(page = page, activeCount = activeCount) {
                    shield = false
                    about = false
                    page = it
                }
            }
        }

        browser.fullscreen?.let { v ->
            AndroidView(
                factory = {
                    (v.parent as? android.view.ViewGroup)?.removeView(v)
                    android.widget.FrameLayout(it).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        addView(v, android.widget.FrameLayout.LayoutParams(-1, -1))
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    val view = LocalView.current
    LaunchedEffect(browser.fullscreen) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        if (browser.fullscreen != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    adding?.let { a -> AddSheet(first = a, onClose = { adding = null }) }
}

@Composable
private fun BottomBar(page: Page, activeCount: Int, onPick: (Page) -> Unit) {
    val c = Ui.c
    Column(Modifier.fillMaxWidth().background(c.card)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().height(68.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Page.entries.forEach { p ->
                val on = p == page
                val pillColor by animateColorAsState(if (on) c.violetBg else Color.Transparent, label = "navPill")
                val tintColor by animateColorAsState(if (on) c.violet else c.muted, label = "navTint")
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onPick(p) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(pillColor)
                                .padding(horizontal = 16.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AdmIcon(p.icon, tintColor, size = 21.dp)
                        }
                        if (p == Page.Downloads && activeCount > 0) {
                            Box(
                                Modifier
                                    .padding(end = 4.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(c.violet)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (activeCount > 99) "99+" else "$activeCount",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    lineHeight = 11.sp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        L.t(p.label),
                        fontSize = 12.sp,
                        fontWeight = if (on) FontWeight.ExtraBold else FontWeight.Bold,
                        color = tintColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun TopBar(
    title: String,
    brandBadge: Boolean = false,
    badge: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = Ui.c
    Column(Modifier.fillMaxWidth().background(c.card).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (brandBadge) {
                Box(
                    Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.gradient),
                    contentAlignment = Alignment.Center,
                ) {
                    AdmIcon(AdmIcons.Download, Color.White, size = 18.dp)
                }
            }
            Text(
                title,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 21.sp,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            badge?.invoke()
            actions()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

@Composable
fun SquareButton(onClick: () -> Unit, tintBg: Color? = null, content: @Composable () -> Unit) {
    val c = Ui.c
    Box(
        Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(tintBg ?: c.soft)
            .border(1.dp, c.line, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private enum class Tab(val label: String) {
    All("tab_all"),
    Running("tab_running"),
    Done("tab_done"),
    Video("video"),
    Torrent("nav_torrent"),
}

@Composable
private fun DownloadsScreen(
    list: List<Download>,
    torrentsOnly: Boolean,
    onOpenBrowser: () -> Unit,
    onAddClick: () -> Unit,
    onSettings: () -> Unit,
) {
    val c = Ui.c
    var tab by remember { mutableStateOf(Tab.All) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf<Download?>(null) }
    val ctx = LocalContext.current
    BackHandler(enabled = searching) { searching = false; query = "" }

    val base = if (torrentsOnly) list.filter { it.torrent } else list
    val activeTotal = base.count { it.running || it.queued }
    val doneTotal = base.count { it.completed }
    val totalSpeed = base.filter { it.running }.sumOf { it.speed }

    Column(Modifier.fillMaxSize()) {
        TopBar(
            title = if (torrentsOnly) L.t("nav_torrent") else L.t("nav_downloads"),
            brandBadge = true,
            badge = if (totalSpeed > 0L) {
                {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(c.greenBg)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AdmIcon(AdmIcons.Bolt, c.green, size = 14.dp)
                        Text(Format.speed(totalSpeed), color = c.green, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            } else {
                null
            },
        ) {
            SquareButton({ searching = !searching; if (!searching) query = "" }) {
                AdmIcon(if (searching) AdmIcons.Close else AdmIcons.Search, if (searching) c.violet else c.ink, size = 19.dp)
            }
            Box {
                SquareButton({ menu = true }) { AdmIcon(AdmIcons.MoreVert, c.ink, size = 19.dp) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.elevated) {
                    DropdownMenuItem(
                        leadingIcon = { AdmIcon(AdmIcons.Play, c.ink, 18.dp) },
                        text = { Text(L.t("resume_all"), color = c.ink) },
                        onClick = {
                            menu = false
                            Engine.startAll()
                            DownloadService.start(ctx)
                        },
                    )
                    DropdownMenuItem(
                        leadingIcon = { AdmIcon(AdmIcons.Pause, c.ink, 18.dp) },
                        text = { Text(L.t("pause_all"), color = c.ink) },
                        onClick = { menu = false; Engine.pauseAll() },
                    )
                    if (doneTotal > 0) {
                        DropdownMenuItem(
                            leadingIcon = { AdmIcon(AdmIcons.Broom, c.ink, 18.dp) },
                            text = { Text(L.t("clear_done"), color = c.ink) },
                            onClick = {
                                menu = false
                                base.filter { it.completed }.forEach { Engine.remove(it.id, false) }
                            },
                        )
                    }
                    DropdownMenuItem(
                        leadingIcon = { AdmIcon(AdmIcons.Settings, c.ink, 18.dp) },
                        text = { Text(L.t("nav_settings"), color = c.ink) },
                        onClick = { menu = false; onSettings() },
                    )
                }
            }
        }

        if (searching) {
            Field(
                value = query,
                onChange = { query = it },
                placeholder = L.t("search_name"),
                ltr = false,
                leading = { AdmIcon(AdmIcons.Search, c.muted, size = 18.dp) },
                trailing = if (query.isNotEmpty()) {
                    {
                        Box(
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable { query = "" }.padding(6.dp),
                        ) { AdmIcon(AdmIcons.Close, c.muted, size = 16.dp) }
                    }
                } else {
                    null
                },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        if (base.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TelemetryChip(
                    label = L.t("stat_active"),
                    value = "$activeTotal",
                    accent = c.violet,
                    bg = c.violetBg,
                    modifier = Modifier.weight(1f),
                )
                TelemetryChip(
                    label = L.t("stat_done"),
                    value = "$doneTotal",
                    accent = c.green,
                    bg = c.greenBg,
                    modifier = Modifier.weight(1f),
                )
                TelemetryChip(
                    label = L.t("stat_speed"),
                    value = if (totalSpeed > 0L) Format.speed(totalSpeed) else "—",
                    accent = c.blue,
                    bg = c.blueBg,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (!torrentsOnly) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Tab.entries.forEach { t ->
                    val on = t == tab
                    val count = when (t) {
                        Tab.All -> base.size
                        Tab.Running -> activeTotal
                        Tab.Done -> doneTotal
                        Tab.Video -> base.count { it.category == "Video" }
                        Tab.Torrent -> base.count { it.torrent }
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .then(
                                if (on) Modifier.background(c.gradient)
                                else Modifier.background(c.chip).border(1.dp, c.line, RoundedCornerShape(20.dp)),
                            )
                            .clickable { tab = t }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            L.t(t.label),
                            color = if (on) Color.White else c.label,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                        if (count > 0) {
                            Text(
                                "$count",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (on) Color.White else c.muted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (on) Color.White.copy(alpha = 0.22f) else c.card)
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }

        val shown = base.filter {
            val inTab = if (torrentsOnly) true else when (tab) {
                Tab.All -> true
                Tab.Running -> it.running || it.queued
                Tab.Done -> it.completed
                Tab.Video -> it.category == "Video"
                Tab.Torrent -> it.torrent
            }
            inTab && (query.isBlank() || it.name.contains(query.trim(), ignoreCase = true))
        }

        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(bottom = 44.dp),
                ) {
                    Box(
                        Modifier
                            .size(78.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(c.violetBg)
                            .border(1.dp, c.line, RoundedCornerShape(24.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AdmIcon(
                            if (torrentsOnly) AdmIcons.Magnet else if (base.isNotEmpty()) AdmIcons.Search else AdmIcons.Download,
                            c.violet,
                            size = 36.dp,
                        )
                    }
                    Text(
                        when {
                            base.isNotEmpty() -> L.t("no_results")
                            torrentsOnly -> L.t("empty_torrent")
                            else -> L.t("empty")
                        },
                        color = c.muted,
                        textAlign = TextAlign.Center,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                    )
                    if (base.isEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.gradient)
                                    .clickable(onClick = onAddClick)
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AdmIcon(AdmIcons.Plus, Color.White, size = 18.dp)
                                Text(L.t("add_download"), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            }
                            if (!torrentsOnly) {
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(c.card)
                                        .border(1.dp, c.line, RoundedCornerShape(14.dp))
                                        .clickable(onClick = onOpenBrowser)
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    AdmIcon(AdmIcons.Globe, c.violet, size = 18.dp)
                                    Text(L.t("open_browser"), color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 96.dp)) {
                items(shown, key = { it.id }) { d ->
                    DownloadRow(d = d, onShowDetails = { inspecting = d })
                }
            }
        }
    }

    inspecting?.let { snap ->
        val live = list.firstOrNull { it.id == snap.id } ?: snap
        DownloadDetailsSheet(d = live, onClose = { inspecting = null })
    }
}

@Composable
private fun TelemetryChip(
    label: String,
    value: String,
    accent: Color,
    bg: Color,
    modifier: Modifier = Modifier,
) {
    val c = Ui.c
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape).background(accent),
        )
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 11.sp, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

fun clipboardLink(ctx: Context): String? {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
    val clip = try { cm.primaryClip } catch (_: Exception) { null } ?: return null
    if (clip.itemCount == 0) return null
    return Files.findLink(clip.getItemAt(0).coerceToText(ctx)?.toString())
}

data class CategoryVisual(val icon: ImageVector, val fg: Color, val bg: Color)

@Composable
fun kindVisual(category: String, torrent: Boolean = false): CategoryVisual {
    val c = Ui.c
    return when {
        torrent -> CategoryVisual(AdmIcons.Magnet, c.green, c.greenBg)
        category == "Video" -> CategoryVisual(AdmIcons.Video, c.red, c.redBg)
        category == "Music" -> CategoryVisual(AdmIcons.Music, c.amber, c.amberBg)
        category == "Compressed" -> CategoryVisual(AdmIcons.Archive, c.blue, c.blueBg)
        category == "Programs" -> CategoryVisual(AdmIcons.Apps, c.green, c.greenBg)
        category == "Documents" -> CategoryVisual(AdmIcons.Document, c.blue, c.blueBg)
        category == "Images" -> CategoryVisual(AdmIcons.ImageIcon, c.violet, c.violetBg)
        else -> CategoryVisual(AdmIcons.Folder, c.label, c.soft)
    }
}

fun kindName(category: String): String = L.t("cat_" + category).let { if (it.startsWith("cat_")) L.t("cat_General") else it }

private fun statusText(d: Download): String = when {
    d.waiting -> L.t("st_waiting_net")
    d.completed -> "${L.t("st_done")} · ${Format.size(d.total ?: d.done)} · ${kindName(d.category)}"
    d.failed -> L.t("st_failed") + if (!d.error.isNullOrBlank()) " · ${d.error}" else ""
    d.status == "Downloading" && d.torrent ->
        listOfNotNull(L.t("nav_torrent"), L.t("sources", d.connections).takeIf { d.connections > 0 }, Format.speed(d.speed).takeIf { d.speed > 0 })
            .joinToString(" · ")
    d.status == "Downloading" -> Format.progressLine(d.done, d.total, d.speed, d.eta)
    d.status == "Connecting" -> L.t("st_connecting")
    d.status == "Queued" -> L.t("st_queued")
    d.status == "Assembling" -> L.t("st_assembling")
    else -> L.t("st_paused") + if (d.done > 0) " · " + Format.progressLine(d.done, d.total, 0, null) else ""
}

@Composable
private fun StatusPill(d: Download) {
    val c = Ui.c
    val (label, fg, bg) = when {
        d.completed -> Triple(L.t("st_done"), c.green, c.greenBg)
        d.failed -> Triple(L.t("st_failed"), c.red, c.redBg)
        d.running -> {
            val pct = if (d.total != null && d.total > 0) "${(d.progress * 100).toInt()}%" else L.t("tab_running")
            Triple(pct, c.violet, c.violetBg)
        }
        d.queued -> Triple(L.t("st_queued"), c.blue, c.blueBg)
        else -> Triple(L.t("st_paused"), c.amber, c.amberBg)
    }
    Text(
        label,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.ExtraBold,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(bg).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRow(d: Download, onShowDetails: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    var menu by remember { mutableStateOf(false) }

    fun open() {
        val i = Files.openIntent(ctx, d.path)
        if (i == null) {
            Toast.makeText(ctx, L.t("file_missing"), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(ctx, L.t("no_app"), Toast.LENGTH_SHORT).show()
        }
    }

    fun resume() {
        if (d.failed) Engine.restart(d.id) else Engine.start(d.id)
        DownloadService.start(ctx)
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, if (d.failed) c.red.copy(alpha = 0.35f) else c.line, RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = { if (d.completed) open() else onShowDetails() },
                onLongClick = { menu = true },
            ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val vis = kindVisual(d.category, d.torrent)
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(vis.bg),
                contentAlignment = Alignment.Center,
            ) {
                AdmIcon(vis.icon, vis.fg, size = 23.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    d.name.ifBlank { d.url },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(textDirection = TextDirection.Content),
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(d)
                    if (d.running && d.connections > 0) {
                        Text(
                            "${d.connections}x",
                            color = c.label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.soft).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        if (d.completed) "${Format.size(d.total ?: d.done)} · ${kindName(d.category)}"
                        else statusText(d),
                        color = if (d.failed) c.red else c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (!d.completed) {
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(d)
                }
            }
            Spacer(Modifier.width(10.dp))
            SquareButton(
                onClick = {
                    when {
                        d.running || d.queued -> Engine.pause(d.id)
                        d.completed -> open()
                        else -> resume()
                    }
                },
                tintBg = when {
                    d.running || d.queued -> c.violetBg
                    d.failed -> c.redBg
                    d.completed -> c.greenBg
                    else -> c.soft
                },
            ) {
                when {
                    d.running || d.queued -> AdmIcon(AdmIcons.Pause, c.violet, size = 19.dp, contentDescription = L.t("pause"))
                    d.completed -> AdmIcon(AdmIcons.OpenExternal, c.green, size = 18.dp, contentDescription = L.t("open"))
                    d.failed -> AdmIcon(AdmIcons.Refresh, c.red, size = 19.dp, contentDescription = L.t("retry"))
                    else -> AdmIcon(AdmIcons.Play, c.ink, size = 20.dp, contentDescription = L.t("resume"))
                }
            }
        }

        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.elevated) {
            DropdownMenuItem(
                leadingIcon = { AdmIcon(AdmIcons.Info, c.ink, 18.dp) },
                text = { Text(L.t("details"), color = c.ink) },
                onClick = { menu = false; onShowDetails() },
            )
            if (d.completed) {
                DropdownMenuItem(
                    leadingIcon = { AdmIcon(AdmIcons.OpenExternal, c.ink, 18.dp) },
                    text = { Text(L.t("open"), color = c.ink) },
                    onClick = { menu = false; open() },
                )
            }
            if (d.running || d.queued) {
                DropdownMenuItem(
                    leadingIcon = { AdmIcon(AdmIcons.Pause, c.ink, 18.dp) },
                    text = { Text(L.t("pause"), color = c.ink) },
                    onClick = { menu = false; Engine.pause(d.id) },
                )
            }
            if (d.paused) {
                DropdownMenuItem(
                    leadingIcon = { AdmIcon(AdmIcons.Play, c.ink, 18.dp) },
                    text = { Text(L.t("resume"), color = c.ink) },
                    onClick = { menu = false; resume() },
                )
            }
            if (d.failed || d.completed) {
                DropdownMenuItem(
                    leadingIcon = { AdmIcon(AdmIcons.Refresh, c.ink, 18.dp) },
                    text = { Text(L.t("download_again"), color = c.ink) },
                    onClick = {
                        menu = false
                        Engine.restart(d.id)
                        DownloadService.start(ctx)
                    },
                )
            }
            if (d.completed) {
                DropdownMenuItem(
                    leadingIcon = { AdmIcon(AdmIcons.Share, c.ink, 18.dp) },
                    text = { Text(L.t("share"), color = c.ink) },
                    onClick = {
                        menu = false
                        if (!FileActions.share(ctx, d.path)) Toast.makeText(ctx, L.t("file_missing"), Toast.LENGTH_SHORT).show()
                    },
                )
            }
            DropdownMenuItem(
                leadingIcon = { AdmIcon(AdmIcons.Close, c.ink, 18.dp) },
                text = { Text(L.t("remove"), color = c.ink) },
                onClick = { menu = false; Engine.remove(d.id, false) },
            )
            DropdownMenuItem(
                leadingIcon = { AdmIcon(AdmIcons.Delete, c.red, 18.dp) },
                text = { Text(L.t("remove_file"), color = c.red) },
                onClick = { menu = false; Engine.remove(d.id, true) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadDetailsSheet(d: Download, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun open() {
        val i = Files.openIntent(ctx, d.path)
        if (i == null) {
            Toast.makeText(ctx, L.t("file_missing"), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(ctx, L.t("no_app"), Toast.LENGTH_SHORT).show()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = state,
        containerColor = c.card,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 14.dp, bottom = 6.dp).size(44.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(c.line))
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val vis = kindVisual(d.category, d.torrent)
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(vis.bg),
                    contentAlignment = Alignment.Center,
                ) {
                    AdmIcon(vis.icon, vis.fg, size = 24.dp)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        d.name.ifBlank { d.url },
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp,
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(textDirection = TextDirection.Content),
                    )
                    Spacer(Modifier.height(4.dp))
                    StatusPill(d)
                }
            }

            if (!d.completed) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.soft)
                        .border(1.dp, c.line, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(statusText(d), color = if (d.failed) c.red else c.label, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    ProgressBar(d)
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.soft)
                    .border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DetailRow(L.t("size"), d.total?.let { Format.size(it) } ?: Format.size(d.done))
                DetailRow(L.t("connections"), if (d.connections > 0) "${d.connections}" else "—")
                DetailRow(L.t("save_path"), Folders.show(d.path))
                if (d.url.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(L.t("link"), fontSize = 12.sp, color = c.muted, fontWeight = FontWeight.Bold)
                            Text(
                                d.url,
                                fontSize = 13.sp,
                                color = c.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(textDirection = TextDirection.Ltr),
                            )
                        }
                        SquareButton({
                            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("url", d.url))
                            Toast.makeText(ctx, L.t("url_copied"), Toast.LENGTH_SHORT).show()
                        }) {
                            AdmIcon(AdmIcons.Copy, c.violet, size = 18.dp, contentDescription = L.t("copy_url"))
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    d.running || d.queued -> DetailButton(L.t("pause"), AdmIcons.Pause, Color.White, c.gradient, Modifier.weight(1f)) {
                        Engine.pause(d.id)
                    }
                    d.completed -> {
                        DetailButton(L.t("open"), AdmIcons.OpenExternal, Color.White, c.gradient, Modifier.weight(1f)) {
                            open()
                        }
                        DetailButton(L.t("share"), AdmIcons.Share, c.ink, SolidColor(c.chip), Modifier.weight(1f)) {
                            if (!FileActions.share(ctx, d.path)) Toast.makeText(ctx, L.t("file_missing"), Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> {
                        DetailButton(
                            if (d.failed) L.t("retry") else L.t("resume"),
                            if (d.failed) AdmIcons.Refresh else AdmIcons.Play,
                            Color.White,
                            c.gradient,
                            Modifier.weight(1f),
                        ) {
                            if (d.failed) Engine.restart(d.id) else Engine.start(d.id)
                            DownloadService.start(ctx)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailButton(L.t("remove"), AdmIcons.Close, c.label, SolidColor(c.soft), Modifier.weight(1f)) {
                    Engine.remove(d.id, false)
                    onClose()
                }
                DetailButton(L.t("remove_file"), AdmIcons.Delete, c.red, SolidColor(c.redBg), Modifier.weight(1f)) {
                    Engine.remove(d.id, true)
                    onClose()
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val c = Ui.c
    Column {
        Text(label, fontSize = 12.sp, color = c.muted, fontWeight = FontWeight.Bold)
        Text(value, fontSize = 14.sp, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DetailButton(
    text: String,
    icon: ImageVector,
    tint: Color,
    bg: androidx.compose.ui.graphics.Brush,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        AdmIcon(icon, tint, size = 18.dp)
        Spacer(Modifier.width(7.dp))
        Text(text, color = tint, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ProgressBar(d: Download) {
    val c = Ui.c
    val unknown = (d.running && (d.total == null || d.total == 0L)) || d.status == "Connecting"
    val target = if (unknown) 0.2f else d.progress
    val frac by animateFloatAsState(target, label = "dlProgress")
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)).background(c.track)) {
        if (frac > 0f) {
            val fill = when {
                d.failed -> SolidColor(c.red)
                d.running || d.queued -> c.bar
                else -> SolidColor(c.muted.copy(alpha = 0.55f))
            }
            Box(
                Modifier
                    .fillMaxWidth(frac)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(fill),
            )
        }
    }
}

/** Adaptive rounded text field. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    ltr: Boolean = true,
    readOnly: Boolean = false,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    val c = Ui.c
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (readOnly) c.soft else c.field)
            .border(1.dp, c.fieldLine, RoundedCornerShape(14.dp))
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.weight(1f).padding(vertical = 11.dp)) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = c.muted, fontSize = 14.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                readOnly = readOnly,
                enabled = !readOnly,
                cursorBrush = SolidColor(c.violet),
                textStyle = TextStyle(
                    fontSize = 14.sp,
                    color = if (readOnly) c.muted else c.ink,
                    fontFamily = Ui.Cairo,
                    textDirection = if (ltr) TextDirection.Ltr else TextDirection.Content,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        trailing?.invoke()
    }
}

@Composable
private fun SettingsScreen(onShield: () -> Unit, onAbout: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    var ytdlp by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) {
        ytdlp = withContext(Dispatchers.IO) { Video.ytdlpVersion() }
    }
    var st by remember { mutableStateOf(Folders.settings()) }
    fun save(
        dir: String? = null,
        cat: Boolean = st.optBoolean("categoryFolders", true),
        conn: Int = st.optInt("connections", 8),
        max: Int = st.optInt("maxActive", 0),
    ) {
        val err = Engine.setSettings(dir, cat, conn, max)
        if (err != null) Toast.makeText(ctx, L.t("not_saved", err), Toast.LENGTH_LONG).show()
        st = Folders.settings()
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(L.t("nav_settings"), brandBadge = true)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionHeader(L.t("sec_appearance"))
            AppearanceCard()
            LanguageCard()

            SectionHeader(L.t("sec_downloads"))
            Box(Modifier.clickable { Folders.pick(ctx) { save(dir = it) } }) {
                SettingCard(AdmIcons.Folder, c.blue, c.blueBg, L.t("save_folder_tap"), Folders.show(st.optString("dir"))) {
                    AdmIcon(AdmIcons.ChevronRight, c.muted, size = 20.dp, mirrorInRtl = true)
                }
            }
            val default = AdmApp.downloadRoot().path
            if (st.optString("dir") != default) {
                Text(
                    L.t("default_folder"),
                    color = c.violet, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { save(dir = default) }.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            OptionCard(AdmIcons.Layers, c.violet, c.violetBg, L.t("cat_folders"), L.t("cat_folders_sub")) {
                Switch(
                    checked = st.optBoolean("categoryFolders", true),
                    onCheckedChange = { save(cat = it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = c.violet,
                        checkedThumbColor = Color.White,
                        uncheckedTrackColor = c.track,
                        uncheckedThumbColor = c.muted,
                        uncheckedBorderColor = c.line,
                    ),
                )
            }
            Choices(AdmIcons.Bolt, c.amber, c.amberBg, L.t("conn_per_file"), listOf(1, 2, 4, 8, 16, 32), st.optInt("connections", 8), { "$it" }) {
                save(conn = it)
            }
            Choices(AdmIcons.Download, c.blue, c.blueBg, L.t("at_once"), listOf(1, 2, 3, 5, 0), st.optInt("maxActive", 0), { if (it == 0) L.t("no_limit") else "$it" }) {
                save(max = it)
            }

            SectionHeader(L.t("sec_privacy"))
            Box(Modifier.clickable(onClick = onShield)) {
                SettingCard(
                    icon = AdmIcons.Shield,
                    iconTint = c.green,
                    iconBg = c.greenBg,
                    title = L.t("adblock_browser"),
                    sub = L.t("adblock_browser_sub", "%,d".format(Shield.adsBlocked)),
                ) {
                    AdmIcon(AdmIcons.ChevronRight, c.muted, size = 20.dp, mirrorInRtl = true)
                }
            }

            SectionHeader(L.t("sec_system"))
            UpdateCard()
            SettingCard(AdmIcons.Video, c.red, c.redBg, L.t("videos"), "yt-dlp $ytdlp")
            Box(Modifier.clickable(onClick = onAbout)) {
                SettingCard(AdmIcons.Info, c.violet, c.violetBg, L.t("about"), L.t("about_sub")) {
                    AdmIcon(AdmIcons.ChevronRight, c.muted, size = 20.dp, mirrorInRtl = true)
                }
            }
            Spacer(Modifier.height(84.dp))
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.8.sp,
        color = Ui.c.muted,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

@Composable
private fun AppearanceCard() {
    val ctx = LocalContext.current
    val c = Ui.c
    val items = listOf(
        Triple(ThemeMode.System, L.t("theme_system"), AdmIcons.AutoTheme),
        Triple(ThemeMode.Light, L.t("theme_light"), AdmIcons.Sun),
        Triple(ThemeMode.Dark, L.t("theme_dark"), AdmIcons.Moon),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.violetBg), contentAlignment = Alignment.Center) {
                AdmIcon(if (c.dark) AdmIcons.Moon else AdmIcons.Sun, c.violet, size = 21.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(L.t("appearance"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.soft)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items.forEach { (mode, label, icon) ->
                val on = ThemePrefs.mode == mode
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .then(if (on) Modifier.background(c.gradient) else Modifier)
                        .clickable { ThemePrefs.set(ctx, mode) }
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AdmIcon(icon, if (on) Color.White else c.label, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        label,
                        color = if (on) Color.White else c.label,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** A new version waits: it stays on top until it is installed. */
@Composable
private fun UpdateBanner() {
    val ctx = LocalContext.current
    val c = Ui.c
    val s = Updater.state
    if (s !is Updater.State.Ready) return
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.gradient)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AdmIcon(AdmIcons.Update, Color.White, size = 20.dp)
        Text(L.t("upd_ready", s.version), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(
            L.t("upd_install"),
            color = c.violet,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .clickable { Updater.install(ctx, s.apk, s.version) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun UpdateCard() {
    val ctx = LocalContext.current
    val c = Ui.c
    val s = Updater.state
    val line = when (s) {
        Updater.State.Idle -> L.t("version", Updater.current(ctx))
        Updater.State.Checking -> L.t("upd_checking")
        is Updater.State.Latest -> L.t("upd_latest", s.version)
        is Updater.State.Downloading -> L.t("upd_downloading", s.version, if (s.permille >= 0) "${s.permille / 10}%" else "")
        is Updater.State.Ready -> L.t("upd_ready", s.version)
        Updater.State.Installing -> L.t("upd_installing")
        is Updater.State.Failed -> L.t("upd_failed", s.why)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.blueBg), contentAlignment = Alignment.Center) {
                AdmIcon(AdmIcons.Update, c.blue, size = 21.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t("upd_title"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
                Text(line, color = if (s is Updater.State.Failed) c.red else c.muted, fontSize = 12.sp)
            }
            val busy = s is Updater.State.Checking || s is Updater.State.Downloading || s is Updater.State.Installing
            Text(
                if (s is Updater.State.Ready) L.t("upd_install") else L.t("upd_check"),
                color = if (busy) c.muted else c.violet,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (busy) c.soft else c.violetBg)
                    .clickable(enabled = !busy) { Updater.check(ctx) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            )
        }
        if (s is Updater.State.Downloading && s.permille >= 0) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.track)) {
                Box(
                    Modifier
                        .fillMaxWidth((s.permille / 1000f).coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(c.bar),
                )
            }
        }
    }
}

@Composable
private fun LanguageCard() {
    val ctx = LocalContext.current
    val c = Ui.c
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.greenBg), contentAlignment = Alignment.Center) {
                AdmIcon(AdmIcons.Language, c.green, size = 21.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(L.t("language"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            L.NAMES.forEach { (code, name) ->
                val on = code == L.lang
                Text(
                    name,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .then(
                            if (on) Modifier.background(c.gradient)
                            else Modifier.background(c.chip).border(1.dp, c.line, RoundedCornerShape(20.dp)),
                        )
                        .clickable { L.set(ctx, code) }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    color = if (on) Color.White else c.label,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun OptionCard(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    sub: String,
    end: @Composable () -> Unit,
) {
    val c = Ui.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(iconBg), contentAlignment = Alignment.Center) {
            AdmIcon(icon, iconTint, size = 21.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
            Text(sub, color = c.muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        end()
    }
}

@Composable
private fun Choices(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    values: List<Int>,
    now: Int,
    label: (Int) -> String,
    onPick: (Int) -> Unit,
) {
    val c = Ui.c
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(iconBg), contentAlignment = Alignment.Center) {
                AdmIcon(icon, iconTint, size = 21.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            values.forEach { v ->
                val on = v == now
                Text(
                    label(v),
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .then(
                            if (on) Modifier.background(c.gradient)
                            else Modifier.background(c.chip).border(1.dp, c.line, RoundedCornerShape(20.dp)),
                        )
                        .clickable { onPick(v) }
                        .padding(horizontal = 15.dp, vertical = 6.dp),
                    color = if (on) Color.White else c.label,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
private fun SettingCard(
    icon: ImageVector,
    iconTint: Color,
    iconBg: Color,
    title: String,
    sub: String,
    end: @Composable (() -> Unit)? = null,
) {
    val c = Ui.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(iconBg), contentAlignment = Alignment.Center) {
            AdmIcon(icon, iconTint, size = 21.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
            Text(sub, color = c.muted, fontSize = 12.sp)
        }
        end?.invoke()
    }
}
