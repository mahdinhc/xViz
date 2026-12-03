@file:OptIn(ExperimentalMaterial3Api::class)

package com.xviz.app

import android.content.Context
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val player = Player()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4DFF1A), onPrimary = Color.Black,
                    secondaryContainer = Color(0xFF1F3A12), onSecondaryContainer = Color.White,
                    surface = Color(0xFF16181D), background = Color(0xFF0E0F12)
                )
            ) { App(player) { keep ->
                if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } }
        }
    }

    override fun onDestroy() { super.onDestroy(); player.release() }
}

private fun displayName(ctx: Context, uri: Uri): String = try {
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (c.moveToFirst() && i >= 0) c.getString(i) else null
    }
} catch (e: Exception) { null } ?: "Song"

private fun fmtTime(sec: Float): String { val s = sec.toInt(); return "%d:%02d".format(s / 60, s % 60) }

private val ASPECTS = listOf("16:9" to 16f / 9f, "9:16" to 9f / 16f, "1:1" to 1f, "4:3" to 4f / 3f)
private val PALETTE = listOf(0x4DFF1A, 0x00E5FF, 0xFF2D95, 0xFFD400, 0xFF3D00, 0xB400FF, 0x3D5AFF, 0xFFFFFF, 0xAAAAAA, 0x000000)

@Composable
fun App(player: Player, keepScreenOn: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var showPresets by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var cancel by remember { mutableStateOf(false) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    LaunchedEffect(Unit) { Store.slots[2].set(Media.renderText(Store.textStr)) }
    DisposableEffect(exporting) { keepScreenOn(exporting); onDispose { keepScreenOn(false) } }

    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            loading = true
            scope.launch {
                try {
                    val name = displayName(ctx, uri)
                    val audio = withContext(Dispatchers.IO) { player.load(ctx, uri); AudioDecoder.decode(ctx, uri) }
                    Store.setAudio(audio, name)
                } catch (e: Exception) { toast("Could not load song: ${e.message}") }
                loading = false
            }
        }
    }
    val pickBg = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val b = withContext(Dispatchers.IO) { Media.loadBitmap(ctx, uri, 2048) }
            if (b != null) { Store.slots[0].set(b); Store.hasBg = true; Store.set(P.BG_MODE, 1f) }
        }
    }
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val b = withContext(Dispatchers.IO) { Media.loadBitmap(ctx, uri, 1024) }
            if (b != null) { Store.slots[1].set(b); Store.hasLogo = true; Store.set(P.LOGO_ON, 1f) }
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().imePadding()
    ) {
        // ---- preview
        Box(Modifier.fillMaxWidth().height(250.dp).background(Color.Black), contentAlignment = Alignment.Center) {
            Preview(player)
        }
        // ---- transport
        var pos by remember { mutableFloatStateOf(0f) }
        var dragging by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { while (true) { if (!dragging) pos = player.time().toFloat(); delay(100) } }
        val dur = player.durationMs / 1000f
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { if (Store.hasAudio) player.toggle() }, enabled = Store.hasAudio && !loading) {
                Text(if (player.playing) "❚❚" else "▶")
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Slider(
                    value = pos.coerceIn(0f, maxOf(dur, 0.01f)), valueRange = 0f..maxOf(dur, 0.01f),
                    onValueChange = { dragging = true; pos = it },
                    onValueChangeFinished = { player.seekTo((pos * 1000).toInt()); dragging = false },
                    enabled = Store.hasAudio
                )
            }
            Text("${fmtTime(pos)} / ${fmtTime(dur)}", fontSize = 12.sp)
        }
        // ---- actions
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { pickSong.launch("audio/*") }) { Text("♪ Song") }
            OutlinedButton(onClick = { showPresets = true }) { Text("Presets") }
            Button(onClick = { if (Store.hasAudio) showExport = true else toast("Load a song first") }) { Text("Export video") }
            ASPECTS.forEachIndexed { i, (n, a) ->
                FilterChip(selected = Store.aspectIndex == i, onClick = { Store.aspectIndex = i; Store.aspect = a }, label = { Text(n) })
            }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (loading) { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Decoding audio…", fontSize = 12.sp) }
            else Text(Store.songName, fontSize = 12.sp, maxLines = 1, color = Color.Gray)
        }
        // ---- tabs
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 4.dp) {
            SECTIONS.forEachIndexed { i, s -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(s) }) }
        }
        val section = SECTIONS[tab]
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            item {
                when (section) {
                    "Background" -> Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { pickBg.launch("image/*") }) { Text("Pick image") }
                        if (Store.hasBg) OutlinedButton(onClick = { Store.slots[0].set(null); Store.hasBg = false; Store.set(P.BG_MODE, 0f) }) { Text("Remove") }
                    }
                    "Logo" -> Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { pickLogo.launch("image/*") }) { Text("Pick logo / cover") }
                        if (Store.hasLogo) OutlinedButton(onClick = { Store.slots[1].set(null); Store.hasLogo = false }) { Text("Remove") }
                    }
                    "Text" -> OutlinedTextField(
                        value = Store.textStr,
                        onValueChange = { Store.textStr = it; Store.slots[2].set(Media.renderText(it)) },
                        label = { Text("Title text (multi-line ok)") },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    )
                    else -> {}
                }
            }
            items(PDEFS.filter { it.section == section }, key = { it.id }) { ParamRow(it) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showPresets) PresetsDialog(onDismiss = { showPresets = false }, toast = ::toast)

    if (showExport) ExportDialog(
        onDismiss = { showExport = false },
        onStart = { w, h, fps, mbps ->
            showExport = false
            val audio = Store.audio ?: return@ExportDialog
            if (player.playing) player.toggle()
            exporting = true; progress = 0f; cancel = false
            val params = Store.snapshot()
            scope.launch(Dispatchers.Default) {
                val tmp = File(ctx.cacheDir, "xviz_export.mp4")
                val result = try {
                    Exporter.export(audio, params, w, h, fps, mbps * 1_000_000, tmp, { progress = it }, { cancel })
                } catch (e: Exception) { e.printStackTrace(); tmp.delete(); toastOnMain(ctx, "Export failed: ${e.message}"); false }
                if (result) {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val where = try { Media.publishVideo(ctx, tmp, "xViz_$stamp") } catch (e: Exception) { "failed: ${e.message}" }
                    toastOnMain(ctx, "Saved: $where")
                } else if (cancel) toastOnMain(ctx, "Export cancelled")
                exporting = false
            }
        }
    )

    if (exporting) AlertDialog(
        onDismissRequest = {}, title = { Text("Exporting video…") },
        text = { Column { LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)); Text("${(progress * 100).toInt()}%  — keep the app open") } },
        confirmButton = { TextButton(onClick = { cancel = true }) { Text("Cancel") } }
    )
}

private suspend fun toastOnMain(ctx: Context, s: String) = withContext(Dispatchers.Main) { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show() }

@Composable
fun Preview(player: Player) {
    val ctx = LocalContext.current
    val view = remember {
        GLSurfaceView(ctx).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            setRenderer(PreviewRenderer { player.time() })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) view.onResume() else if (e == Lifecycle.Event.ON_PAUSE) view.onPause()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxHeight().aspectRatio(Store.aspect, matchHeightConstraintsFirst = true))
}

@Composable
fun ParamRow(d: PDef) {
    val v = Store.ui[d.id]
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        when (d.type) {
            PType.FLOAT, PType.INT -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(d.label, fontSize = 13.sp)
                    Text(if (d.type == PType.INT) v.toInt().toString() else "%.2f".format(v), fontSize = 13.sp, color = Color.Gray)
                }
                Slider(value = v.coerceIn(d.min, d.max), valueRange = d.min..d.max, onValueChange = {
                    Store.set(d.id, if (d.type == PType.INT) it.roundToInt().toFloat() else it)
                })
            }
            PType.BOOL -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(d.label, fontSize = 13.sp)
                Switch(checked = v > 0.5f, onCheckedChange = { Store.set(d.id, if (it) 1f else 0f) })
            }
            PType.CHOICE -> {
                Text(d.label, fontSize = 13.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    d.choices.forEachIndexed { i, c ->
                        FilterChip(selected = v.toInt() == i, onClick = { Store.set(d.id, i.toFloat()) }, label = { Text(c) })
                    }
                }
            }
            PType.COLOR -> ColorRow(d, v)
        }
    }
}

@Composable
fun ColorRow(d: PDef, v: Float) {
    val c = v.toInt()
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Text(d.label, fontSize = 13.sp, modifier = Modifier.width(80.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PALETTE.forEach { p ->
                Box(Modifier.size(26.dp).clip(CircleShape).background(Color(0xFF000000.toInt() or p))
                    .border(if (p == c) 2.dp else 1.dp, if (p == c) Color.White else Color.DarkGray, CircleShape)
                    .clickable { Store.set(d.id, p.toFloat()) })
            }
        }
        TextButton(onClick = { open = !open }) { Text("RGB") }
    }
    if (open) {
        listOf("R" to 16, "G" to 8, "B" to 0).forEach { (n, shift) ->
            val comp = (c shr shift) and 255
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(n, Modifier.width(20.dp), fontSize = 12.sp)
                Slider(value = comp.toFloat(), valueRange = 0f..255f, onValueChange = {
                    val nc = (c and (255 shl shift).inv()) or (it.roundToInt() shl shift)
                    Store.set(d.id, nc.toFloat())
                })
            }
        }
    }
}

@Composable
fun PresetsDialog(onDismiss: () -> Unit, toast: (String) -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var users by remember { mutableStateOf(Presets.userNames(ctx)) }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Presets") },
        text = {
            LazyColumn(Modifier.height(380.dp)) {
                item { Text("Built-in", color = Color.Gray, fontSize = 12.sp) }
                items(Presets.builtIn.keys.toList()) { n ->
                    TextButton(onClick = { Store.setAll(Presets.builtIn[n]!!); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text(n) }
                }
                if (users.isNotEmpty()) item { Text("Yours", color = Color.Gray, fontSize = 12.sp) }
                items(users) { n ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { Presets.loadUser(ctx, n)?.let { Store.setAll(it) }; onDismiss() }, modifier = Modifier.weight(1f)) { Text(n) }
                        TextButton(onClick = { Presets.deleteUser(ctx, n); users = Presets.userNames(ctx) }) { Text("✕") }
                    }
                }
                item {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Save current as…") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            if (name.isNotBlank()) { Presets.saveUser(ctx, name.trim(), Store.snapshot()); users = Presets.userNames(ctx); name = "" }
                        }) { Text("Save") }
                        TextButton(onClick = { clip.setText(AnnotatedString(Presets.toJson("xViz preset", Store.snapshot()).toString())); toast("Preset JSON copied") }) { Text("Copy JSON") }
                        TextButton(onClick = {
                            try {
                                val (n, a) = Presets.fromJson(JSONObject(clip.getText()?.text ?: ""))
                                Store.setAll(a); Store.slots[2].set(Media.renderText(Store.textStr)); toast("Imported $n"); onDismiss()
                            } catch (e: Exception) { toast("Clipboard has no valid preset") }
                        }) { Text("Paste") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun ExportDialog(onDismiss: () -> Unit, onStart: (w: Int, h: Int, fps: Int, mbps: Int) -> Unit) {
    var res by remember { mutableIntStateOf(1) }
    var fps by remember { mutableIntStateOf(30) }
    var mbps by remember { mutableIntStateOf(12) }
    fun even(x: Float) = ((x / 2f).roundToInt() * 2)
    val short = when (res) { 0 -> 720; 1 -> 1080; else -> 1440 }
    val ar = Store.aspect
    val w = if (ar >= 1f) even(short * ar) else short
    val h = if (ar >= 1f) short else even(short / ar)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Export video") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Resolution", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("720p", "1080p", "1440p").forEachIndexed { i, n -> FilterChip(selected = res == i, onClick = { res = i }, label = { Text(n) }) }
                }
                Text("Frame rate", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(30, 60).forEach { f -> FilterChip(selected = fps == f, onClick = { fps = f }, label = { Text("$f fps") }) }
                }
                Text("Bitrate", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(6, 12, 20, 30).forEach { b -> FilterChip(selected = mbps == b, onClick = { mbps = b }, label = { Text("$b Mbps") }) }
                }
                Text("Output: ${w}×${h}  •  saved to Movies/xViz", fontSize = 12.sp, color = Color.Gray)
            }
        },
        confirmButton = { Button(onClick = { onStart(w, h, fps, mbps) }) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
