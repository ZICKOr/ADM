package com.adm.download

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** About the app (as the Windows program's Help > About). */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler { onBack() }
    fun open(url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(L.t("about")) {
            SquareButton(onBack) { Text(if (L.rtl) "→" else "←", fontSize = 18.sp, color = Ui.Ink, fontWeight = FontWeight.Bold) }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.size(88.dp).clip(RoundedCornerShape(24.dp)).background(Ui.Gradient), contentAlignment = Alignment.Center) {
                Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.size(88.dp))
            }
            Text("ADM", fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, color = Ui.Ink)
            Text(L.t("version", Updater.current(ctx)), color = Ui.Muted, fontSize = 14.sp)
            Text(L.t("coded_by"), color = Ui.Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)

            Spacer(Modifier.height(4.dp))
            LinkButton("⬇ " + L.t("official_page"), Ui.Ink, Modifier.fillMaxWidth()) {
                open("https://github.com/ZICKOr/ADM/releases/latest")
            }
            Text(L.t("only_official"), color = Ui.Muted, fontSize = 13.sp, textAlign = TextAlign.Center)

            Spacer(Modifier.height(6.dp))
            Text(L.t("rights"), color = Ui.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(90.dp))
        }
    }
}

@Composable
private fun LinkButton(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(color)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, maxLines = 1) }
}
