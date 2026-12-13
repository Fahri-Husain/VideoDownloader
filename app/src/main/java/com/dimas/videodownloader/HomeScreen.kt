package com.dimas.videodownloader

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AppHeader(onBack: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().height(68.dp).background(HeaderBackground)
            .padding(start = if (onBack == null) 16.dp else 4.dp, top = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = "Kembali", tint = Color.White)
            }
        }
        Text(
            "Video Downloader",
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = if (onBack == null) 0.dp else 4.dp, top = 6.dp)
        )
    }
}

@Composable
fun HomeScreen(onOpenWebsite: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        AppHeader()
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            SourceButton("Website", R.drawable.ic_website, enabled = true, onClick = onOpenWebsite)
            SourceButton("TikTok", R.drawable.ic_tiktok, enabled = false)
            SourceButton("Instagram", R.drawable.ic_instagram, enabled = false)
        }
    }
}

@Composable
private fun SourceButton(label: String, @DrawableRes icon: Int, enabled: Boolean, onClick: () -> Unit = {}) {
    Column(
        modifier = Modifier.width(80.dp).alpha(if (enabled) 1f else 0.35f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Image(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(52.dp).clip(CircleShape)
                .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
        )
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}