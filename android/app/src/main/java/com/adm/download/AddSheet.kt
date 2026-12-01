package com.adm.download

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.adm.download.engine.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What the link turned out to be. */
private sealed class Found {
    data object Empty : Found()
    data object Checking : Found()
    data object LookingVideo : Found()
    data class File(val name: String, val size: Long?, val category: String) : Found()
    data class Video(val page: VideoPage) : Found()
    data class Problem(val text: String) : Found()
}

private val CONNECTIONS = listOf(1, 2, 4, 8, 16, 32)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(first: Adding, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var link by remember(first) { mutableStateOf(first.link) }
    var fromClipboard by remember(first) { mutableStateOf(first.fromClipboard) }
    var name by remember { mutableStateOf("") }
    var nameEdited by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<Found>(Found.Empty) }
    var connections by remember { mutableStateOf(Folders.settings().optInt("connections", 8).coerceIn(1, 32)) }
    var folder by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(link) {
        val url = link.trim()
        if (Torrents.isFile(url)) {
            val n = java.io.File(url).name.removeSuffix(".torrent").removeSuffix(".TORRENT")
            if (!nameEdited) name = ""
            found = Found.File(n, null, "General")
            return@LaunchedEffect
        }
        if (!Files.isLink(url)) {
            found = if (url.isEmpty()) Found.Empty else Found.Problem(L.t("not_link"))
            return@LaunchedEffect
        }
        val same = url == first.link.trim()
        if (same && first.fileName != null) {
            if (!nameEdited) name = first.fileName
            found = Found.File(first.fileName, first.size, Engine.categoryOf(first.fileName))
            return@LaunchedEffect
        }
        delay(500)
        if (url.startsWith("magnet:", ignoreCase = true)) {
            found = Found.File("", null, "General")
            return@LaunchedEffect
        }
        val asVideo = suspend {
            found = Found.LookingVideo
            val r = withContext(Dispatchers.IO) { Video.look(ctx, url) }
            found = r.fold(
                onSuccess = { p ->
                    picked = p.qualities.firstOrNull()?.key
                    Found.Video(p)
                },
                onFailure = {
                    if (same && first.media.isNotEmpty()) {
                        picked = "media:0"
                        Found.Problem(L.t("no_qualities_media"))
                    } else {
                        Found.Problem(L.t("no_video", it.message))
                    }
                },
            )
        }
        if (Video.isVideoSite(url) || (same && first.videoPage)) {
            asVideo()
            return@LaunchedEffect
        }
        found = Found.Checking
        val o = withContext(Dispatchers.IO) { JSONObject(Engine.probe(url)) }
        when {
            o.has("error") -> found = Found.Problem(o.getString("error"))
            o.optBoolean("page") -> asVideo()
            else -> {
                val n = o.optString("name")
                if (!nameEdited) name = n
                found = Found.File(n, if (o.isNull("size")) null else o.optLong("size"), o.optString("category", "General"))
            }
        }
    }

    fun add(start: Boolean) {
        val url = link.trim()
        val f = found
        val same = url == first.link.trim()
        val pickedMedia = picked?.takeIf { it.startsWith("media:") }?.removePrefix("media:")?.toIntOrNull()?.let { first.media.getOrNull(it) }
        val id = when {
            pickedMedia != null -> Engine.add(pickedMedia.url, null, pickedMedia.referer, first.cookies, first.userAgent, connections, folder, start)
            Torrents.isFile(url) -> Engine.add(url, name.trim().ifEmpty { null }, null, null, null, connections, folder, start)
            !Files.isLink(url) -> 0L
            f is Found.Video -> {
                val key = picked ?: return
                Engine.addVideo(f.page.page, key, null, folder, start)
            }
            f is Found.LookingVideo || f is Found.Checking -> return
            else -> {
                if (Engine.find(url) != 0L) {
                    Toast.makeText(ctx, L.t("in_list"), Toast.LENGTH_SHORT).show()
                    return
                }
                Engine.add(
                    url, name.trim().ifEmpty { null },
                    if (same) first.referer else null, if (same) first.cookies else null, if (same) first.userAgent else null,
                    connections, folder, start,
                )
            }
        }
        if (id == 0L) {
            Toast.makeText(ctx, L.t("cant_add"), Toast.LENGTH_SHORT).show()
            return
        }
        if (start) DownloadService.start(ctx)
        Toast.makeText(ctx, if (start) L.t("started") else L.t("added_later"), Toast.LENGTH_SHORT).show()
        onClose()
    }

    val body: @Composable () -> Unit = {
        Column(
            Modifier
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp, top = if (first.dialog) 18.dp else 0.dp)
                .then(if (first.dialog) Modifier else Modifier.navigationBarsPadding())
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.gradient),
                    contentAlignment = Alignment.Center,
                ) {
                    AdmIcon(AdmIcons.Download, Color.White, size = 20.dp)
                }
                Text(
                    if (first.dialog) L.t("dl_details") else L.t("new_dl"),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 19.sp,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                SquareButton(onClose) { AdmIcon(AdmIcons.Close, c.ink, size = 18.dp, contentDescription = L.t("close")) }
            }

            Label(if (Torrents.isFile(link.trim())) L.t("torrent_file") else if (fromClipboard) L.t("link_clip") else L.t("link"))
            Field(
                value = link,
                onChange = { link = it; fromClipboard = false },
                placeholder = "https://…",
                readOnly = first.locked,
                leading = { AdmIcon(AdmIcons.Link, c.muted, size = 18.dp) },
                trailing = if (!first.locked) {
                    {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.violetBg)
                                .clickable { clipboardLink(ctx)?.let { link = it; fromClipboard = true } }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AdmIcon(AdmIcons.Paste, c.violet, size = 15.dp)
                            Text(L.t("paste"), color = c.violet, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                } else {
                    null
                },
            )

            if (!first.locked) {
                Row(
                    Modifier
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.chip)
                        .border(1.dp, c.line, RoundedCornerShape(10.dp))
                        .clickable { Torrents.pick(ctx) { link = it; fromClipboard = false } }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AdmIcon(AdmIcons.Magnet, c.violet, size = 16.dp)
                    Text(L.t("pick_torrent"), color = c.violet, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            when (val f = found) {
                Found.Empty -> {}
                Found.Checking -> Waiting(L.t("checking"))
                Found.LookingVideo -> Waiting(L.t("looking_video"))
                is Found.Problem -> Text(f.text, color = c.red, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                is Found.Video -> VideoChoices(f.page, picked) { picked = it }
                is Found.File -> {
                    Label(L.t("file_name"))
                    Field(name, { name = it; nameEdited = true }, placeholder = L.t("from_server"))
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(L.t("size"), fontSize = 12.sp, color = c.muted, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
                            Box_(f.size?.let { Format.size(it) } ?: L.t("unknown"))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(L.t("cat_General"), fontSize = 12.sp, color = c.muted, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
                            Box_(kindName(f.category))
                        }
                    }
                    Label(L.t("connections"))
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CONNECTIONS.forEach { n ->
                            val on = connections == n
                            Text(
                                "${n}x",
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .then(
                                        if (on) Modifier.background(c.gradient)
                                        else Modifier.background(c.chip).border(1.dp, c.line, RoundedCornerShape(12.dp)),
                                    )
                                    .clickable { connections = n }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                color = if (on) Color.White else c.label,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp,
                            )
                        }
                    }
                    Label(L.t("save_to_tap"))
                    FolderBox(folder ?: Engine.folderFor(name.ifBlank { f.name })) { Folders.pick(ctx) { folder = it } }
                }
            }

            if (first.media.isNotEmpty() && link.trim() == first.link.trim()) {
                Label(L.t("other_files"))
                first.media.forEachIndexed { i, m ->
                    val key = "media:$i"
                    val on = picked == key
                    val icon = when {
                        m.kind in setOf("m3u8", "mpd") -> AdmIcons.Stream
                        m.kind in setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav") -> AdmIcons.Music
                        else -> AdmIcons.Video
                    }
                    Row(
                        Modifier
                            .padding(top = 6.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (on) c.violetBg else c.soft)
                            .border(if (on) 2.dp else 1.dp, if (on) c.violet else c.line, RoundedCornerShape(14.dp))
                            .clickable { picked = key }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AdmIcon(icon, if (on) c.violet else c.muted, size = 20.dp)
                        Text(
                            m.url.substringBefore('?').substringAfterLast('/').ifBlank { m.url },
                            fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.ink, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            style = TextStyle(textDirection = TextDirection.Ltr),
                        )
                        Text(
                            if (m.kind in setOf("m3u8", "mpd")) L.t("stream") else m.kind.uppercase(),
                            fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = c.label,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.card).padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                        if (on) AdmIcon(AdmIcons.CheckCircle, c.violet, size = 18.dp)
                    }
                }
            }

            val f2 = found
            val mediaPick = picked?.takeIf { it.startsWith("media:") }?.removePrefix("media:")?.toIntOrNull()?.let { first.media.getOrNull(it) }
            if (f2 is Found.Video || mediaPick != null) {
                val ext = mediaPick?.kind ?: (f2 as? Found.Video)?.page?.qualities?.firstOrNull { it.key == picked }?.ext ?: "mp4"
                Label(L.t("save_to_tap"))
                FolderBox(folder ?: Engine.folderFor("video.$ext")) { Folders.pick(ctx) { folder = it } }
            }

            Spacer(Modifier.height(16.dp))
            val ready = found is Found.File || (found is Found.Video && picked != null) || picked?.startsWith("media:") == true
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier
                        .weight(2f)
                        .height(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (ready) c.gradient else SolidColor(c.violet.copy(alpha = 0.35f)))
                        .clickable(enabled = ready) { add(true) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AdmIcon(AdmIcons.Download, Color.White, size = 19.dp)
                    Spacer(Modifier.width(7.dp))
                    Text(L.t("start_dl"), color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                }
                Row(
                    Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.chip)
                        .border(1.dp, c.line, RoundedCornerShape(14.dp))
                        .clickable(enabled = ready) { add(false) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AdmIcon(AdmIcons.Clock, c.label, size = 17.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(L.t("later"), color = c.label, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
            }
        }
    }

    if (first.dialog) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(
                Modifier
                    .padding(horizontal = 18.dp)
                    .fillMaxWidth()
                    .heightIn(max = 650.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(24.dp)),
            ) { body() }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onClose,
            sheetState = state,
            containerColor = c.card,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(Modifier.padding(top = 14.dp, bottom = 6.dp).size(44.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(c.line))
            },
        ) { body() }
    }
}

@Composable
private fun FolderBox(path: String, onClick: () -> Unit) {
    val c = Ui.c
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.field)
            .border(1.dp, c.fieldLine, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AdmIcon(AdmIcons.Folder, c.blue, size = 20.dp)
        Text(Folders.show(path), fontSize = 14.sp, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(L.t("change"), color = c.violet, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 12.sp, color = Ui.c.muted, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
}

@Composable
private fun Box_(text: String, modifier: Modifier = Modifier) {
    val c = Ui.c
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.field)
            .border(1.dp, c.fieldLine, RoundedCornerShape(14.dp))
            .then(modifier)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) { Text(text, fontSize = 14.sp, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun Waiting(text: String) {
    val c = Ui.c
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), color = c.violet, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(text, color = c.label, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun VideoChoices(page: VideoPage, picked: String?, onPick: (String) -> Unit) {
    val c = Ui.c
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.soft)
            .border(1.dp, c.violet.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(13.dp)).background(c.gradient), contentAlignment = Alignment.Center) {
            AdmIcon(AdmIcons.Video, Color.White, size = 24.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                page.title.ifBlank { L.t("video") },
                fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = c.ink, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = TextStyle(textDirection = TextDirection.Content),
            )
            Text(L.t("found_video"), color = c.muted, fontSize = 12.sp)
        }
    }
    Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState())) {
        page.qualities.forEach { q ->
            val on = q.key == picked
            Row(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (on) c.violetBg else c.soft)
                    .border(if (on) 2.dp else 1.dp, if (on) c.violet else c.line, RoundedCornerShape(14.dp))
                    .clickable { onPick(q.key) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AdmIcon(if (q.audio) AdmIcons.Music else AdmIcons.Video, if (on) c.violet else c.muted, size = 19.dp)
                Column(Modifier.weight(1f)) {
                    Text(if (q.audio) L.t("audio_only") else q.label, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = c.ink)
                    if (q.sub.isNotBlank()) Text(q.sub, fontSize = 12.sp, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    q.ext.uppercase(),
                    fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = c.label,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.card).padding(horizontal = 8.dp, vertical = 2.dp),
                )
                if (q.size > 0) Text(Format.size(q.size), fontSize = 13.sp, color = c.muted)
                if (on) AdmIcon(AdmIcons.CheckCircle, c.violet, size = 18.dp)
            }
        }
    }
}
