package com.adm.download

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** About ADM screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = Ui.c
    BackHandler { onBack() }
    fun open(url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
    val features = listOf("Multi-Thread", "HLS / DASH", "BitTorrent", "Ad Shield")
    Column(Modifier.fillMaxSize()) {
        TopBar(L.t("about")) {
            SquareButton(onBack) { AdmIcon(AdmIcons.ArrowBack, c.ink, size = 19.dp, mirrorInRtl = true) }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.card)
                    .border(1.dp, c.line, RoundedCornerShape(24.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(84.dp).clip(RoundedCornerShape(24.dp)).background(c.gradient),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.size(76.dp))
                }
                Text("ADM", fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, color = c.ink)
                Text(
                    "v${Updater.current(ctx)}",
                    color = c.violet,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(c.violetBg).padding(horizontal = 12.dp, vertical = 4.dp),
                )
                Text(L.t("coded_by"), color = c.label, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    features.forEach { tag ->
                        Text(
                            tag,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = c.label,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.soft)
                                .border(1.dp, c.line, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            LinkButton(L.t("official_page"), AdmIcons.Download, Color.White, c.gradient, Modifier.fillMaxWidth()) {
                open("https://github.com/ZICKOr/ADM/releases/latest")
            }
            LinkButton(L.t("github_repo"), AdmIcons.OpenExternal, c.ink, SolidColor(c.card), Modifier.fillMaxWidth().border(1.dp, c.line, RoundedCornerShape(14.dp))) {
                open("https://github.com/ZICKOr/ADM")
            }

            Text(L.t("only_official"), color = c.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(L.t("rights"), color = c.muted, fontSize = 12.sp)
            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun LinkButton(
    text: String,
    icon: ImageVector,
    tint: Color,
    bg: Brush,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AdmIcon(icon, tint, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, color = tint, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, maxLines = 1)
    }
}
