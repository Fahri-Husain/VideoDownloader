package com.dimas.videodownloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val Blue = Color(0xFF4F7CF0)

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent { MaterialTheme { AppScreen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) {
            i.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.input = (vm.input + "\n" + it).trim() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(vm: MainViewModel) {
    val view = LocalView.current
    val busy = vm.busy
    SideEffect { view.keepScreenOn = busy }   // layar tetap menyala selama proses berjalan
    val clipboard = LocalClipboardManager.current
    val readyCount = vm.items.count { it.status == ItemStatus.READY }

    Scaffold(topBar = { TopAppBar(title = { Text("Video Downloader") }) }) { pad ->
        LazyColumn(
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                OutlinedTextField(
                    value = vm.input,
                    onValueChange = { vm.input = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 200.dp),
                    label = { Text("Tempel satu atau banyak link") }
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = { clipboard.getText()?.text?.let { vm.input = (vm.input + "\n" + it).trim() } }
                    ) { Text("Tempel") }

                    if (!vm.resolving) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = vm::search,
                            enabled = vm.input.isNotBlank()
                        ) { Text("Cari Video") }
                    } else {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = vm::stopResolve,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) { Text("Hentikan") }
                    }
                }
            }
            if (vm.items.isNotEmpty()) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (readyCount > 1) {
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = vm::downloadAll,
                                colors = ButtonDefaults.buttonColors(containerColor = Blue)
                            ) { Text("Unduh Semua ($readyCount)") }
                        }
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = vm::clearAll, enabled = !busy) {
                            Text("Hapus Semua")
                        }
                    }
                }
            }
            items(vm.items, key = { it.id }) { ItemCard(it, vm) }
        }
    }
}

@Composable
fun Thumbnail(bmp: ImageBitmap?, loading: Boolean, note: String) {
    Box(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
            )
        } else {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                } else if (note.isNotBlank()) {
                    Text(
                        "Cover tidak tersedia ($note)",
                        color = Color.Gray,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun ItemCard(item: QueueItem, vm: MainViewModel) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val hasMedia = item.stream != null
            if (hasMedia) Thumbnail(item.thumb, item.thumbLoading, item.thumbNote)

            Text(
                item.fileName.ifBlank { item.sourceUrl },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            when (item.status) {
                ItemStatus.QUEUED -> Text("Menunggu antrean", style = MaterialTheme.typography.bodySmall)

                ItemStatus.RESOLVING -> {
                    Text(item.message, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }

                ItemStatus.READY -> {
                    if (item.message.isNotBlank()) Text(item.message, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { vm.download(item.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue)
                    ) { Text("↓  Unduh Video") }
                    TextButton(onClick = { vm.remove(item.id) }) { Text("Hapus") }
                }

                ItemStatus.DOWNLOADING -> {
                    val pct = if (item.progress >= 0f) " ${(item.progress * 100).toInt()}%" else ""
                    Text(item.message + pct, style = MaterialTheme.typography.bodySmall)
                    if (item.progress < 0f) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { item.progress }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { vm.cancel(item.id) }) { Text("Batal") }
                }

                ItemStatus.DONE -> {
                    Text("Selesai — ${item.message}", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.download(item.id) }) { Text("Unduh lagi") }
                        TextButton(onClick = { vm.remove(item.id) }) { Text("Hapus") }
                    }
                }

                ItemStatus.FAILED -> {
                    Text(item.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.retry(item.id) }) { Text("Coba lagi") }
                        TextButton(onClick = { vm.remove(item.id) }) { Text("Hapus") }
                    }
                }
            }
        }
    }
}
