package com.adm.download

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class QuickSite(val name: String, val url: String, val tag: String, val color: Color)

private val QUICK_SITES = listOf(
    QuickSite("YouTube", "https://youtube.com", "YT", Color(0xFFEF4444)),
    QuickSite("Vimeo", "https://vimeo.com", "VM", Color(0xFF06B6D4)),
    QuickSite("SoundCloud", "https://soundcloud.com", "SC", Color(0xFFF97316)),
    QuickSite("Dailymotion", "https://dailymotion.com", "DM", Color(0xFF3B82F6)),
    QuickSite("GitHub", "https://github.com", "GH", Color(0xFF6347FF)),
    QuickSite("Archive", "https://archive.org", "AR", Color(0xFF10B981)),
)

@Composable
fun BrowserScreen(b: Browser, onShieldSettings: () -> Unit, onAdd: (Adding) -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    var editing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var shieldMenu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    BackHandler(enabled = b.canBack && b.fullscreen == null) { b.back() }

    Column(Modifier.fillMaxSize()) {
        // Omnibox bar: protection badge, address pill, overflow menu
        Column(Modifier.fillMaxWidth().background(c.card).statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val off = Shield.isAllowed(b.site) || !Shield.ready
                Box {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (off) c.soft else c.greenBg)
                            .border(1.dp, if (off) c.line else c.green.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                            .clickable { shieldMenu = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AdmIcon(
                            if (off) AdmIcons.ShieldOff else AdmIcons.Shield,
                            if (off) c.muted else c.green,
                            size = 18.dp,
                        )
                        if (!off && b.blockedHere > 0) {
                            Text(
                                "${b.blockedHere}",
                                color = c.green,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp,
                            )
                        }
                    }
                    DropdownMenu(expanded = shieldMenu, onDismissRequest = { shieldMenu = false }, containerColor = c.elevated) {
                        Text(
                            when {
                                !Shield.ready -> L.t("lists_preparing")
                                b.site == null -> L.t("adblock_on")
                                Shield.isAllowed(b.site) -> L.t("adblock_off_site", b.site)
                                else -> L.t("blocked_here", b.blockedHere)
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = c.label, fontSize = 14.sp,
                        )
                        if (b.site != null) {
                            DropdownMenuItem(
                                text = { Text(if (Shield.isAllowed(b.site)) L.t("site_on") else L.t("site_off"), color = c.ink) },
                                onClick = { shieldMenu = false; b.toggleSite() },
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = { AdmIcon(AdmIcons.Shield, c.green, 18.dp) },
                            text = { Text(L.t("adblock_settings"), color = c.ink) },
                            onClick = { shieldMenu = false; onShieldSettings() },
                        )
                    }
                }

                Row(
                    Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.field)
                        .border(1.dp, if (editing) c.violet else c.fieldLine, RoundedCornerShape(14.dp))
                        .padding(start = 12.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!editing && b.url.startsWith("https")) {
                        AdmIcon(AdmIcons.Lock, c.green, size = 15.dp)
                    } else if (!editing && b.url.isEmpty()) {
                        AdmIcon(AdmIcons.Search, c.muted, size = 16.dp)
                    }
                    BasicTextField(
                        value = if (editing) typed else b.url.removePrefix("https://").removePrefix("http://").removeSuffix("/"),
                        onValueChange = { typed = it },
                        singleLine = true,
                        cursorBrush = SolidColor(c.violet),
                        textStyle = TextStyle(fontSize = 14.sp, color = c.ink, fontFamily = Ui.Cairo, textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = {
                            b.open(typed)
                            editing = false
                            focus.clearFocus()
                        }),
                        modifier = Modifier.weight(1f).onFocusChanged {
                            if (it.isFocused && !editing) {
                                editing = true
                                typed = b.url
                            } else if (!it.isFocused) {
                                editing = false
                            }
                        },
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (!editing && b.url.isEmpty()) Text(L.t("search_hint"), color = c.muted, fontSize = 14.sp)
                                inner()
                            }
                        },
                    )
                    if (editing && typed.isNotEmpty()) {
                        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { typed = "" }.padding(6.dp)) {
                            AdmIcon(AdmIcons.Close, c.muted, size = 16.dp)
                        }
                    } else if (!editing && b.url.isNotEmpty()) {
                        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { b.reload() }.padding(6.dp)) {
                            AdmIcon(AdmIcons.Refresh, c.muted, size = 17.dp)
                        }
                    }
                }

                Box {
                    SquareButton({ menu = true }) { AdmIcon(AdmIcons.MoreVert, c.ink, size = 19.dp) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.elevated) {
                        if (b.url.isNotEmpty()) {
                            DropdownMenuItem(
                                leadingIcon = { AdmIcon(AdmIcons.Home, c.ink, 18.dp) },
                                text = { Text(L.t("home"), color = c.ink) },
                                onClick = { menu = false; b.home() },
                            )
                            DropdownMenuItem(
                                leadingIcon = { AdmIcon(AdmIcons.Copy, c.ink, 18.dp) },
                                text = { Text(L.t("copy_link"), color = c.ink) },
                                onClick = {
                                    menu = false
                                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("link", b.url))
                                    Toast.makeText(ctx, L.t("copied"), Toast.LENGTH_SHORT).show()
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { AdmIcon(AdmIcons.Download, c.violet, 18.dp) },
                                text = { Text(L.t("dl_from_page"), color = c.ink) },
                                onClick = { menu = false; onAdd(b.videoSheet()) },
                            )
                            DropdownMenuItem(
                                leadingIcon = { AdmIcon(AdmIcons.OpenExternal, c.ink, 18.dp) },
                                text = { Text(L.t("open_other"), color = c.ink) },
                                onClick = {
                                    menu = false
                                    try {
                                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(b.url)))
                                    } catch (_: Exception) {
                                    }
                                },
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = { AdmIcon(AdmIcons.Shield, c.green, 18.dp) },
                            text = { Text(L.t("adblock_settings"), color = c.ink) },
                            onClick = { menu = false; onShieldSettings() },
                        )
                    }
                }
            }

            // Compact browser navigation bar while viewing a web page
            if (b.url.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NavToolButton(AdmIcons.ArrowBack, enabled = b.canBack, mirrorInRtl = true) { b.back() }
                    NavToolButton(AdmIcons.ArrowForward, enabled = b.canForward, mirrorInRtl = true) { b.forward() }
                    NavToolButton(AdmIcons.Home, enabled = true) { b.home() }
                    NavToolButton(AdmIcons.Refresh, enabled = true) { b.reload() }
                    NavToolButton(AdmIcons.Download, enabled = true, accent = true) { onAdd(b.videoSheet()) }
                }
            }

            Box(Modifier.fillMaxWidth().height(2.dp).background(c.line)) {
                if (b.progress in 0.01f..0.99f) {
                    Box(Modifier.fillMaxWidth(b.progress).fillMaxHeight().background(c.bar))
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = {
                    (b.web.parent as? ViewGroup)?.removeView(b.web)
                    b.web
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (b.url.isEmpty()) StartPage(b)

            // Floating download pill for detected media / video pages
            val files = b.media.size
            if (b.url.isNotEmpty() && (files > 0 || b.isVideoPage())) {
                Row(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(18.dp)
                        .shadow(12.dp, RoundedCornerShape(18.dp), ambientColor = c.violet, spotColor = c.violet)
                        .clip(RoundedCornerShape(18.dp))
                        .background(c.gradient)
                        .clickable { onAdd(b.videoSheet()) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdmIcon(AdmIcons.Download, Color.White, size = 19.dp)
                    Text(
                        if (b.isVideoPage()) L.t("dl_video") else if (files == 1) L.t("file_on_page") else L.t("files_on_page", files),
                        color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp,
                    )
                }
            }

            // Shield blocked popup/redirect notice
            b.notice?.let { n ->
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 82.dp)
                        .fillMaxWidth()
                        .shadow(8.dp, RoundedCornerShape(14.dp))
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.noticeBg)
                        .border(1.dp, c.line.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdmIcon(AdmIcons.Shield, c.green, size = 18.dp)
                    Text(n.text, color = c.noticeInk, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (n.url != null) {
                        Text(L.t("open"), color = Color(0xFFA799FF), fontWeight = FontWeight.ExtraBold, modifier = Modifier.clickable { b.openNotice() }.padding(6.dp))
                    }
                    Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { b.notice = null }.padding(6.dp)) {
                        AdmIcon(AdmIcons.Close, c.noticeInk, size = 16.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun NavToolButton(
    icon: ImageVector,
    enabled: Boolean,
    accent: Boolean = false,
    mirrorInRtl: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Ui.c
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) c.violetBg else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        AdmIcon(
            icon,
            tint = when {
                !enabled -> c.muted.copy(alpha = 0.4f)
                accent -> c.violet
                else -> c.label
            },
            size = 19.dp,
            mirrorInRtl = mirrorInRtl,
        )
    }
}

@Composable
private fun StartPage(b: Browser) {
    val c = Ui.c
    var q by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().background(c.page).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier.size(72.dp).clip(RoundedCornerShape(22.dp)).background(c.gradient),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.size(64.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(L.t("adm_browser"), fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, color = c.ink)
            Text(L.t("browser_tagline"), color = c.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
        Field(
            value = q,
            onChange = { q = it },
            placeholder = L.t("search_hint"),
            leading = { AdmIcon(AdmIcons.Search, c.muted, size = 18.dp) },
            trailing = {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.gradient)
                        .clickable { b.open(q) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(L.t("go"), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                }
            },
        )

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                L.t("quick_sites").uppercase(),
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.8.sp,
                color = c.muted,
                modifier = Modifier.padding(start = 4.dp),
            )
            QUICK_SITES.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { site ->
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(c.card)
                                .border(1.dp, c.line, RoundedCornerShape(16.dp))
                                .clickable { b.open(site.url) }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(site.color.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(site.tag, color = site.color, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            }
                            Text(site.name, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("%,d".format(Shield.adsBlocked), L.t("stat_ads"), c.green, c.greenBg, Modifier.weight(1f))
            Stat("%,d".format(Shield.popupsBlocked), L.t("stat_popups"), c.violet, c.violetBg, Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Stat(n: String, label: String, accent: Color, accentBg: Color, modifier: Modifier = Modifier) {
    val c = Ui.c
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(vertical = 14.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(10.dp)).background(accentBg).padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(n, color = accent, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
        }
        Text(label, color = c.muted, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 16.sp)
    }
}

/** Protection settings screen. */
@Composable
fun ShieldSettings(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    var sites by remember { mutableStateOf(false) }
    BackHandler { if (sites) sites = false else onBack() }
    Column(Modifier.fillMaxSize()) {
        TopBar(if (sites) L.t("allowed_sites") else L.t("adblock")) {
            SquareButton({ if (sites) sites = false else onBack() }) {
                AdmIcon(AdmIcons.ArrowBack, c.ink, size = 19.dp, mirrorInRtl = true)
            }
        }
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sites) {
                if (Shield.allowed.isEmpty()) {
                    Text(
                        L.t("no_allowed"),
                        color = c.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp),
                    )
                }
                Shield.allowed.sorted().forEach { s ->
                    Card {
                        Text(s, fontWeight = FontWeight.Bold, color = c.ink, modifier = Modifier.weight(1f), style = TextStyle(textDirection = TextDirection.Ltr))
                        Text(
                            L.t("remove_short"),
                            color = c.red,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(c.redBg)
                                .clickable { Shield.allow(s, false) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat("%,d".format(Shield.adsBlocked), L.t("stat_ads_short"), c.green, c.greenBg, Modifier.weight(1f))
                Stat("%,d".format(Shield.popupsBlocked), L.t("stat_popups_short"), c.violet, c.violetBg, Modifier.weight(1f))
            }
            Toggle(L.t("t_ads"), L.t("t_ads_sub"), Shield.ads) { Shield.set("ads", it) }
            Toggle(L.t("t_popups"), L.t("t_popups_sub"), Shield.popups) { Shield.set("popups", it) }
            Toggle(L.t("t_trackers"), L.t("t_trackers_sub"), Shield.trackers) { Shield.set("trackers", it) }
            Toggle(L.t("t_cookies"), L.t("t_cookies_sub"), Shield.cookies) { Shield.set("cookies", it) }
            Toggle(L.t("t_annoy"), L.t("t_annoy_sub"), Shield.annoyances) { Shield.set("annoyances", it) }
            Card(Modifier.clickable { sites = true }) {
                Column(Modifier.weight(1f)) {
                    Text(L.t("allowed_sites"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
                    Text(L.t("allowed_sub"), color = c.muted, fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${Shield.allowed.size}", color = c.violet, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                    AdmIcon(AdmIcons.ChevronRight, c.muted, size = 18.dp, mirrorInRtl = true)
                }
            }
            Card {
                Column(Modifier.weight(1f)) {
                    Text(L.t("lists"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
                    val t = Shield.listsTime
                    Text(
                        Shield.status.let { if (it.isEmpty()) "" else L.t(it) }.ifEmpty {
                            if (t == 0L) L.t("never_loaded") else L.t("last_update", SimpleDateFormat("d/M · HH:mm", Locale.US).format(Date(t * 1000)))
                        },
                        color = c.muted, fontSize = 12.sp,
                    )
                }
                Text(
                    L.t("update"),
                    color = c.violet, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.violetBg)
                        .clickable { Shield.updateNow(ctx) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
            Text(
                L.t("lists_note"),
                color = c.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val c = Ui.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .then(modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = Ui.c
    Card {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.ink)
            Text(sub, color = c.muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = on,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = c.violet,
                checkedThumbColor = Color.White,
                uncheckedTrackColor = c.track,
                uncheckedThumbColor = c.muted,
                uncheckedBorderColor = c.line,
            ),
        )
    }
}
