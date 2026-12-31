package com.tonesplat.studio.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.BandSource
import com.tonesplat.studio.engine.BlendMode
import com.tonesplat.studio.engine.EffectKind
import com.tonesplat.studio.engine.LayerDefinition
import com.tonesplat.studio.engine.PinMaskId
import com.tonesplat.studio.engine.SongSection
import com.tonesplat.studio.engine.StudioProject
import com.tonesplat.studio.engine.TimelineClip
import com.tonesplat.studio.engine.TimelineLengthMode
import com.tonesplat.studio.engine.TimelineState
import com.tonesplat.studio.engine.TransitionKind
import com.tonesplat.studio.engine.ensureTimeline
import com.tonesplat.studio.engine.moveClip
import com.tonesplat.studio.engine.snapToBeat
import com.tonesplat.studio.engine.trimClip
import com.tonesplat.studio.engine.trimClipStart
import com.tonesplat.studio.engine.intNumber
import com.tonesplat.studio.engine.jsonParams
import com.tonesplat.studio.engine.number
import com.tonesplat.studio.engine.text
import com.tonesplat.studio.gl.StudioPreviewView
import com.tonesplat.studio.lyrics.ModelKind
import java.io.File
import android.graphics.Paint as AndroidPaint
import android.graphics.Typeface as AndroidTypeface

private val TABS = listOf("Create" to "01", "Style" to "02", "Lyrics" to "03", "Export" to "04")

@Composable
fun StudioApp(vm: StudioViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var previewRef by remember { mutableStateOf<StudioPreviewView?>(null) }

    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(vm::importAudio) }
    val pickArtwork = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(vm::importArtwork) }
    val pickLyrics = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(vm::importLyrics) }
    val pickClip = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(vm::addClipImage) }
    val pickClipVideo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(vm::addClipVideo) }
    val openBundle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::openBundle) }
    val createBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(vm::saveBundle) }
    val createLrc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> uri?.let { vm.exportLyricsText(it, false) } }
    val createJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> uri?.let { vm.exportLyricsText(it, true) } }
    val importAsr = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.importModel(it, ModelKind.ASR) } }
    val importAligner = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.importModel(it, ModelKind.ALIGNER) } }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startCamera(lifecycleOwner) else vm.stopCamera()
    }
    fun requestCamera() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            vm.startCamera(lifecycleOwner)
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(lifecycleOwner, previewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> previewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> previewRef?.onPause()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            previewRef?.onPause()
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF130F1B), Ink, Ink))),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp).verticalScroll(rememberScrollState())
                .statusBarsPadding().navigationBarsPadding().padding(bottom = 32.dp),
        ) {
            TopBar(
                title = ui.project?.title ?: "Tone-Splat Session",
                canSave = ui.project != null,
                onOpen = { openBundle.launch(arrayOf("*/*")) },
                onSave = { createBundle.launch("tonesplat-project.tsplat") },
                onHelp = { showGuide = true },
            )

            if (ui.busyMessage != null) Banner(ui.busyMessage!!, Cyan, loading = true)
            if (ui.error != null) Banner(ui.error!!, Danger, onDismiss = vm::dismissError)
            if (ui.notice != null) Banner(ui.notice!!, Lime, onDismiss = vm::dismissNotice)

            val project = ui.project
            if (showGuide) {
                GuideSheet(
                    vm = vm, ui = ui, project = project,
                    onDismiss = { showGuide = false },
                    onPickAudio = { showGuide = false; pickAudio.launch("audio/*") },
                    onPickArtwork = { showGuide = false; pickArtwork.launch("image/*") },
                    onPickPhoto = { showGuide = false; pickClip.launch("image/*") },
                    onPickVideo = { showGuide = false; pickClipVideo.launch("video/*") },
                    onSaveBundle = { showGuide = false; createBundle.launch("tonesplat-project.tsplat") },
                    onOpenBundle = { showGuide = false; openBundle.launch(arrayOf("*/*")) },
                    onRequestCamera = { showGuide = false; requestCamera() },
                    onImportAsr = { showGuide = false; importAsr.launch(null) },
                    onImportAligner = { showGuide = false; importAligner.launch(null) },
                )
            }
            if (project == null) {
                Onboarding(ui, onPickAudio = { pickAudio.launch("audio/*") }, onPickArtwork = { pickArtwork.launch("image/*") })
            } else {
                Spacer(Modifier.height(8.dp))
                PreviewCard(
                    ui = ui,
                    project = project,
                    onPreviewRef = { view -> previewRef = view },
                    bindHolder = { view -> view.holder = vm.previewHolder },
                )
                Transport(ui, project, onToggle = vm::togglePlayback, onSeek = vm::seekToFrame)
                TabRow(selected = selectedTab, onSelect = { selectedTab = it })
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = Panel,
                    border = BorderStroke(1.dp, Hairline),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 18.dp)) {
                        when (selectedTab) {
                            0 -> CreateTab(vm, ui, project,
                                onPickPhoto = { pickClip.launch("image/*") }, onPickVideo = { pickClipVideo.launch("video/*") })
                            1 -> StyleTab(vm, project)
                            2 -> LyricsTab(vm, ui, project, onPickLyrics = { pickLyrics.launch("*/*") }, onExportLrc = { createLrc.launch("tonesplat-lyrics.lrc") }, onExportJson = { createJson.launch("tonesplat-lyrics.json") })
                            else -> ExportTab(vm, ui, project, context)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrandMark(size: Int = 38) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0xFF1E1728)).border(1.dp, Hairline, CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val r = this.size.minDimension * 0.46f
            drawCircle(Coral, radius = r * 0.18f, center = c)
            drawArc(Coral.copy(alpha = 0.9f), 200f, 250f, false, topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2, r * 2), style = Stroke(width = 2.4.dp.toPx()))
            drawArc(Cream.copy(alpha = 0.75f), 20f, 190f, false, topLeft = Offset(c.x - r * 0.68f, c.y - r * 0.68f), size = Size(r * 1.36f, r * 1.36f), style = Stroke(width = 1.8.dp.toPx()))
        }
    }
}

@Composable
private fun TopBar(title: String, canSave: Boolean, onOpen: () -> Unit, onSave: () -> Unit, onHelp: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        BrandMark()
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("TONE-SPLAT", style = MaterialTheme.typography.labelLarge, letterSpacing = 2.2.sp, color = Cream)
            Text("MP3 → MP4 STUDIO  ·  ${title.take(26)}", style = MaterialTheme.typography.labelSmall, color = Coral, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onHelp, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp), modifier = Modifier.height(36.dp)) {
            Text("HELP", style = MaterialTheme.typography.labelMedium, color = Coral)
        }
        TextButton(onClick = onOpen) { Text("OPEN", style = MaterialTheme.typography.labelMedium, color = Cream.copy(alpha = 0.8f)) }
        Spacer(Modifier.width(2.dp))
        OutlinedButton(onClick = onSave, enabled = canSave, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, if (canSave) Coral else Hairline),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(36.dp)) {
            Text("SAVE", style = MaterialTheme.typography.labelMedium, color = if (canSave) Coral else Faint)
        }
    }
}

@Composable
private fun Banner(text: String, accent: Color, loading: Boolean = false, onDismiss: (() -> Unit)? = null) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), shape = RoundedCornerShape(14.dp), color = accent.copy(alpha = 0.11f), border = BorderStroke(1.dp, accent.copy(alpha = 0.32f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(15.dp), color = accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = Cream, modifier = Modifier.weight(1f))
            if (onDismiss != null) Text("DISMISS", style = MaterialTheme.typography.labelSmall, color = accent, modifier = Modifier.clickable { onDismiss() }.padding(start = 10.dp))
        }
    }
}

// ---------------- Onboarding ----------------

@Composable
private fun Onboarding(ui: StudioUiState, onPickAudio: () -> Unit, onPickArtwork: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(14.dp).clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF23182B), Color(0xFF17131F), Color(0xFF101017)))),
    ) {
        Canvas(Modifier.fillMaxWidth().height(280.dp)) {
            val c = Offset(size.width * 0.86f, size.height * 0.2f)
            for (i in 0..6) drawCircle(Coral.copy(alpha = 0.10f - i * 0.012f), radius = 42.dp.toPx() + i * 26.dp.toPx(), center = c, style = Stroke(width = 1.5.dp.toPx()))
            drawCircle(Lime.copy(alpha = 0.5f), radius = 4.dp.toPx(), center = c)
        }
        Column(Modifier.padding(22.dp)) {
            Text("AI MUSIC → MP4 STUDIO", style = MaterialTheme.typography.labelMedium, color = Lime, letterSpacing = 1.6.sp)
            Spacer(Modifier.height(14.dp))
            Text("Turn a track into a tone-splat film.", style = MaterialTheme.typography.displayMedium, color = Cream)
            Spacer(Modifier.height(12.dp))
            Text(
                "Drop in your song and one artwork. Tone-Splat reads the bass, mids, highs and transients, pushes your painting with impasto light and radial splats, then renders a real MP4 frame by frame — on this phone, offline.",
                style = MaterialTheme.typography.bodyMedium, color = Muted,
            )
            Spacer(Modifier.height(22.dp))
            SourceCard("01  AUDIO", if (ui.hasAudio) ui.audioName ?: "Track ready" else "Choose an MP3, WAV, M4A or AAC track", ui.hasAudio, if (ui.hasAudio) "REPLACE" else "CHOOSE MP3", onPickAudio)
            Spacer(Modifier.height(10.dp))
            SourceCard("02  ARTWORK", if (ui.hasArtwork) ui.artworkName ?: "Artwork ready" else "Choose a painting, photo or textured still", ui.hasArtwork, if (ui.hasArtwork) "REPLACE" else "CHOOSE IMAGE", onPickArtwork)
            Spacer(Modifier.height(18.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Impasto relief", "Radial ripples", "Tone splats", "Feedback trails", "Local lyrics", "MediaCodec MP4").forEach { Tag(it) }
            }
            Spacer(Modifier.height(14.dp))
            Text("Your uploaded artwork stays read-only. Height, normal and pin maps are separate derived layers.", style = MaterialTheme.typography.bodySmall, color = Faint)
        }
    }
}

@Composable
private fun Tag(text: String, accent: Color = Cream) {
    Surface(shape = RoundedCornerShape(50), color = accent.copy(alpha = 0.07f), border = BorderStroke(1.dp, Hairline)) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = accent.copy(alpha = 0.86f), modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
    }
}

@Composable
private fun SourceCard(kicker: String, body: String, ready: Boolean, actionLabel: String, onClick: () -> Unit, enabled: Boolean = true) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, if (ready) Lime.copy(alpha = 0.35f) else Hairline)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(if (ready) Lime else Coral))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(kicker, style = MaterialTheme.typography.labelSmall, color = if (ready) Lime else Coral)
                Spacer(Modifier.height(3.dp))
                Text(body, style = MaterialTheme.typography.titleMedium, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Coral.copy(alpha = 0.7f)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 11.dp, vertical = 0.dp), modifier = Modifier.height(34.dp)) {
                Text(actionLabel, style = MaterialTheme.typography.labelSmall, color = Coral)
            }
        }
    }
}

// ---------------- Preview & transport ----------------

@Composable
private fun PreviewCard(ui: StudioUiState, project: StudioProject, onPreviewRef: (StudioPreviewView) -> Unit, bindHolder: (StudioPreviewView) -> Unit) {
    val ratio = project.exportSettings.width.toFloat() / project.exportSettings.height
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.then(if (ratio < 1f) Modifier.fillMaxWidth(0.56f) else Modifier.fillMaxWidth()).padding(horizontal = 14.dp).aspectRatio(ratio)
                .clip(RoundedCornerShape(24.dp)).background(Color(0xFF07070A)).border(1.dp, Hairline, RoundedCornerShape(24.dp)),
        ) {
            AndroidView(
                factory = { ctx -> StudioPreviewView(ctx).also { view -> bindHolder(view); onPreviewRef(view) } },
                update = { view -> bindHolder(view) },
                modifier = Modifier.fillMaxSize(),
            )
            Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Tag("● LIVE PREVIEW", Lime)
                Tag("${project.exportSettings.width}×${project.exportSettings.height} · ${project.fps} FPS", Cream)
            }
            if (ui.busyMessage != null) {
                Box(Modifier.fillMaxSize().background(Color(0xAA0B0A0F)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(28.dp), color = Coral, strokeWidth = 3.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("WORKING", style = MaterialTheme.typography.labelMedium, color = Cream)
                    }
                }
            }
        }
    }
}

@Composable
private fun Transport(ui: StudioUiState, project: StudioProject, onToggle: () -> Unit, onSeek: (Int) -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), shape = RoundedCornerShape(22.dp), color = InkSoft, border = BorderStroke(1.dp, Hairline)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(50.dp).clip(CircleShape).background(if (ui.isPlaying) Cream else Coral).clickable(enabled = !ui.export.running) { onToggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (ui.isPlaying) "II" else "▶", color = Color(0xFF180B06), fontWeight = FontWeight.Black, fontSize = 17.sp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${formatTime(ui.currentFrame.toDouble() / project.fps)}  /  ${formatTime(project.frameCount.toDouble() / project.fps)}", style = MaterialTheme.typography.titleMedium, color = Cream)
                    Text("FRAME ${"%05d".format(ui.currentFrame)} / ${"%05d".format(project.frameCount)}  ·  ${"%.1f".format(ui.bpm ?: 0.0)} BPM", style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("${project.layers.count { it.enabled }} FX", style = MaterialTheme.typography.labelMedium, color = Lime)
                    Text(if (ui.isPlaying) "PLAYING" else "READY", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
            Spacer(Modifier.height(10.dp))
            Timeline(project = project, waveform = ui.waveform, currentFrame = ui.currentFrame, onSeek = onSeek)
        }
    }
}

@Composable
private fun Timeline(project: StudioProject, waveform: FloatArray, currentFrame: Int, onSeek: (Int) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().height(46.dp).clip(shape).background(Color(0xFF0E0C14)).border(1.dp, Hairline, shape)) {
        Canvas(Modifier.fillMaxSize().pointerInput(project.frameCount) {
            awaitEachGesture {
                val down = awaitFirstDown()
                var x = down.position.x
                fun seek(px: Float) {
                    val f = ((px / size.width) * (project.frameCount - 1)).toInt().coerceIn(0, project.frameCount - 1)
                    onSeek(f)
                }
                seek(x)
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull() ?: break
                    x = change.position.x
                    if (change.pressed) { seek(x); change.consume() } else break
                }
            }
        }) {
            // Real RMS envelope from the deterministic AudioFeatureFrame[] analysis.
            val w = size.width
            val h = size.height
            val playX = (currentFrame.toFloat() / maxOf(1, project.frameCount - 1)) * w
            if (waveform.isNotEmpty()) {
                val n = waveform.size
                val barW = w / n
                for (i in 0 until n) {
                    val amp = waveform[i].coerceIn(0f, 1f)
                    val tall = (h * 0.14f) + amp * (h * 0.62f)
                    val x = i * barW + barW * 0.5f
                    drawLine(if (x <= playX) Coral.copy(alpha = 0.9f) else Muted.copy(alpha = 0.5f), Offset(x, h / 2 - tall / 2), Offset(x, h / 2 + tall / 2), strokeWidth = maxOf(1.2f, barW * 0.5f))
                }
            } else {
                for (i in 0..32) {
                    val x = w * i / 32f
                    drawLine(Hairline, Offset(x, h * 0.32f), Offset(x, h * 0.68f), strokeWidth = 1.4f)
                }
            }
            project.lyricsTrack.events.forEach { e ->
                val x = (e.startMs / 1000.0 / (project.frameCount.toDouble() / project.fps) * w).toFloat().coerceIn(0f, w)
                drawCircle(Lime.copy(alpha = 0.9f), radius = 2.6.dp.toPx(), center = Offset(x, 7.dp.toPx()))
            }
            drawLine(Coral, Offset(playX, 0f), Offset(playX, h), strokeWidth = 2.4.dp.toPx())
            drawCircle(Cream, radius = 4.2.dp.toPx(), center = Offset(playX, h / 2))
        }
    }
}

private fun formatTime(sec: Double): String {
    val s = maxOf(0.0, sec)
    val m = (s / 60).toInt()
    val r = s - m * 60
    return "%d:%05.2f".format(m, r)
}

@Composable
private fun TabRow(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TABS.forEachIndexed { i, (label, num) ->
            val active = i == selected
            Surface(
                shape = RoundedCornerShape(50),
                color = if (active) Cream else Color.Transparent,
                border = BorderStroke(1.dp, if (active) Cream else Hairline),
                modifier = Modifier.clickable { onSelect(i) },
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(num, style = MaterialTheme.typography.labelSmall, color = if (active) CoralDeep else Faint)
                    Spacer(Modifier.width(6.dp))
                    Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = if (active) Color(0xFF17120D) else Muted)
                }
            }
        }
    }
}

// ---------------- Reusable controls ----------------

@Composable
private fun SectionHead(kicker: String, title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(kicker, style = MaterialTheme.typography.labelSmall, color = Coral)
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, color = Cream)
        if (body != null) {
            Spacer(Modifier.height(5.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun Pill(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) Coral else Color(0xFF221E2E),
        border = BorderStroke(1.dp, if (selected) Coral else Hairline),
        modifier = Modifier.clickable(enabled = enabled) { onClick() },
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = if (selected) Color(0xFF1A0A05) else if (enabled) Cream.copy(alpha = 0.82f) else Faint,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp))
    }
}

@Composable
private fun Selector(label: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Muted)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, text) -> Pill(text, value == selected) { onSelect(value) } }
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String, steps: Int = 0, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Muted)
            Text(valueText, style = MaterialTheme.typography.labelSmall, color = Cream)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = Coral, activeTrackColor = Coral, inactiveTrackColor = Hairline),
            modifier = Modifier.height(32.dp),
        )
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = Cream)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = Faint)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF1A0A05), checkedTrackColor = Coral, uncheckedThumbColor = Muted, uncheckedTrackColor = Hairline))
    }
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier) {
    if (primary) {
        Button(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(13.dp), modifier = modifier,
            colors = ButtonDefaults.buttonColors(containerColor = Coral, contentColor = Color(0xFF1A0A05), disabledContainerColor = Hairline, disabledContentColor = Faint)) {
            Text(text.uppercase(), style = MaterialTheme.typography.labelMedium)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(13.dp), modifier = modifier, border = BorderStroke(1.dp, if (enabled) Hairline else Hairline.copy(alpha = 0.5f))) {
            Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = if (enabled) Cream else Faint)
        }
    }
}

// ---------------- Tab 1: Create ----------------

@Composable
private fun CreateTab(
    vm: StudioViewModel, ui: StudioUiState, project: StudioProject,
    onPickPhoto: () -> Unit, onPickVideo: () -> Unit,
) {
    val timeline = ensureTimeline(project.timeline, project.durationSec)
    val duration = project.frameCount.toDouble() / project.fps
    var selectedClipId by rememberSaveable { mutableStateOf<String?>(null) }
    var overlayText by rememberSaveable { mutableStateOf("") }
    val selected = timeline.clips.firstOrNull { it.id == selectedClipId }

    SectionHead("01 / CREATE", "Make your music video", "Add a song and a picture in the Help drawer. Then add video or photo clips here. Drag a clip to move it and drag its edges to trim it.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton("Add video", onPickVideo, primary = true, enabled = !ui.export.running, modifier = Modifier.weight(1f))
        ActionButton("Add photo", onPickPhoto, enabled = !ui.export.running, modifier = Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))
    ClipTimeline(
        project = project, timeline = timeline, sections = ui.sections, currentFrame = ui.currentFrame,
        selectedClipId = selectedClipId,
        onSelect = { selectedClipId = it },
        onSeek = { sec -> vm.seekToFrame((sec * project.fps).toInt().coerceIn(0, project.frameCount - 1)) },
        onClipChange = { clip -> vm.updateClip(clip.id) { clip } },
    )
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Pill("Find beats", false, enabled = !ui.export.running) { vm.detectTimelineBeats() }
        Pill("Fit to beats", false, enabled = timeline.clips.isNotEmpty() && !ui.export.running) { vm.arrangeTimelineToBeats() }
        Pill("Fit to sections", false, enabled = timeline.clips.isNotEmpty() && ui.sections.isNotEmpty() && !ui.export.running) { vm.arrangeTimelineToSections() }
        Pill(if (timeline.snapToBeats) "Snap: on" else "Snap: off", timeline.snapToBeats, enabled = !ui.export.running) { vm.updateTimeline { t, _ -> t.copy(snapToBeats = !t.snapToBeats) } }
    }
    if (selected != null) {
        Spacer(Modifier.height(10.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, Coral.copy(alpha = 0.45f))) {
            Column(Modifier.padding(12.dp)) {
                Text(selected.name, style = MaterialTheme.typography.titleSmall, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${if (selected.isVideo) "VIDEO" else "PHOTO"}  ·  ${formatTime(selected.startSec)} – ${formatTime(selected.endSec)}  ·  layer ${selected.layer + 1}", style = MaterialTheme.typography.labelSmall, color = Muted)
                LabeledSlider("Zoom (resize picture)", selected.scale.toFloat(), 0.5f..2f, "${"%.2f".format(selected.scale)}×") { v ->
                    vm.updateClip(selected.id) { it.copy(scale = v.toDouble()) }
                }
                LabeledSlider("Opacity", selected.opacity.toFloat(), 0.1f..1f, "${"%.0f".format(selected.opacity * 100)}%") { v ->
                    vm.updateClip(selected.id) { it.copy(opacity = v.toDouble()) }
                }
                LabeledSlider("Fade in", selected.transitionSec.toFloat(), 0f..2f, "${"%.1f".format(selected.transitionSec)} s") { v ->
                    vm.updateClip(selected.id) {
                        val tr = if (v <= 0.01f) TransitionKind.cut else if (it.transition == TransitionKind.cut) TransitionKind.fade else it.transition
                        it.copy(transitionSec = v.toDouble(), transition = tr)
                    }
                }
                Selector("Enter effect", listOf("fade" to "Fade", "cut" to "Cut", "slide" to "Slide", "zoom" to "Zoom", "splatWipe" to "Splat"), selected.transition.name) { v ->
                    vm.updateClip(selected.id) { it.copy(transition = TransitionKind.valueOf(v), transitionSec = if (v == "cut") 0.0 else maxOf(it.transitionSec, 0.4)) }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("Bring to front", false, enabled = !ui.export.running) { vm.bringClipToFront(selected.id) }
                    Pill("Send to back", false, enabled = !ui.export.running) { vm.sendClipToBack(selected.id) }
                    Pill("Move to start", false, enabled = !ui.export.running) { vm.moveClipToStart(selected.id) }
                    Pill("Move to end", false, enabled = !ui.export.running) { vm.moveClipToEnd(selected.id) }
                    Pill("Split here", false, enabled = !ui.export.running) { vm.splitClipAtPlayhead(selected.id) }
                    Pill("Delete", false, enabled = !ui.export.running) { vm.removeTimelineClip(selected.id); selectedClipId = null }
                }
            }
        }
    } else if (timeline.clips.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("Tap a clip block on the timeline to edit it. Tap the song bar to move the playhead.", style = MaterialTheme.typography.bodySmall, color = Faint)
    } else {
        Spacer(Modifier.height(6.dp))
        Text("No clips yet. Your artwork and music effects carry the whole song until you add one.", style = MaterialTheme.typography.bodySmall, color = Faint)
    }

    Spacer(Modifier.height(14.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
    Text("TEXT & STICKERS", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = overlayText, onValueChange = { overlayText = it.take(60) }, singleLine = true, placeholder = { Text("Words on screen…", color = Faint) },
            modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp), textStyle = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        ActionButton("Add text", { vm.addTimelineOverlay(com.tonesplat.studio.engine.OverlayKind.text, overlayText); overlayText = "" }, primary = true, enabled = overlayText.isNotBlank() && !ui.export.running)
    }
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            com.tonesplat.studio.engine.OverlayKind.star to "Star",
            com.tonesplat.studio.engine.OverlayKind.bolt to "Bolt",
            com.tonesplat.studio.engine.OverlayKind.splat to "Splat",
            com.tonesplat.studio.engine.OverlayKind.ring to "Ring",
        ).forEach { (kind, label) ->
            Pill("+ $label", false, enabled = !ui.export.running) { vm.addTimelineOverlay(kind) }
        }
    }
    if (timeline.overlays.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            timeline.overlays.forEach { o ->
                val label = if (o.kind == com.tonesplat.studio.engine.OverlayKind.text) "\"${o.text.take(14)}\" ×" else "${o.kind.name} ×"
                Pill(label, false, enabled = !ui.export.running) { vm.removeTimelineOverlay(o.id) }
            }
        }
    }

    Spacer(Modifier.height(14.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
    Text("EXPORT SHAPE & LENGTH", style = MaterialTheme.typography.labelSmall, color = Muted)
    Selector("Shape", com.tonesplat.studio.engine.TIMELINE_EXPORT_PRESETS.map { it.id to it.label }, timeline.exportPresetId) { id -> vm.setTimelineExportPreset(id) }
    Selector(
        "Length",
        listOf(
            TimelineLengthMode.s15.name to "15 seconds",
            TimelineLengthMode.s30.name to "30 seconds",
            TimelineLengthMode.s60.name to "60 seconds",
            TimelineLengthMode.whole.name to "Whole song",
        ),
        timeline.lengthMode.name,
    ) { v -> vm.setTimelineLengthMode(TimelineLengthMode.valueOf(v)) }
    Spacer(Modifier.height(4.dp))
    Text(
        "The whole song is ${"%.1f".format(duration)} s with ${ui.sections.size} sections. A shorter length trims the exported MP4 only. Render on the Export tab.",
        style = MaterialTheme.typography.bodySmall, color = Faint,
    )
}

@Composable
private fun ClipTimeline(
    project: StudioProject,
    timeline: TimelineState,
    sections: List<SongSection>,
    currentFrame: Int,
    selectedClipId: String?,
    onSelect: (String?) -> Unit,
    onSeek: (Double) -> Unit,
    onClipChange: (TimelineClip) -> Unit,
) {
    val duration = (project.frameCount.toDouble() / project.fps).coerceAtLeast(0.1)
    val playhead = (currentFrame.toDouble() / project.fps).coerceIn(0.0, duration)
    val latestTimeline by rememberUpdatedState(timeline)
    val latestDuration by rememberUpdatedState(duration)
    val latestOnClipChange by rememberUpdatedState(onClipChange)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val labelPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 26f
            typeface = AndroidTypeface.create(AndroidTypeface.SANS_SERIF, AndroidTypeface.BOLD)
        }
    }
    val stripShape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(112.dp).clip(stripShape).background(Color(0xFF0E0C14)).border(1.dp, Hairline, stripShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val tl = latestTimeline
                        val dur = latestDuration
                        val x0 = down.position.x
                        val edge = 24.dp.toPx()
                        val sorted = tl.clips.sortedByDescending { it.layer }
                        var hit: TimelineClip? = null
                        var mode = 0 // 1 = move, 2 = trim start, 3 = trim end
                        for (c in sorted) {
                            val sx = (c.startSec / dur * w).toFloat()
                            val ex = (c.endSec / dur * w).toFloat()
                            if (kotlin.math.abs(x0 - sx) <= edge && x0 < ex) { hit = c; mode = 2; break }
                            if (kotlin.math.abs(x0 - ex) <= edge && x0 > sx) { hit = c; mode = 3; break }
                            if (x0 > sx && x0 < ex) { hit = c; mode = 1; break }
                        }
                        if (hit != null) latestOnSelect(hit.id) else latestOnSelect(null)
                        if (hit == null) latestOnSeek((x0 / w * dur).toDouble().coerceIn(0.0, dur))
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            if (!change.pressed) break
                            val dx = change.position.x - x0
                            if (hit == null) {
                                latestOnSeek((change.position.x / w * dur).toDouble().coerceIn(0.0, dur))
                                change.consume()
                            } else if (kotlin.math.abs(dx) > 3f || moved) {
                                moved = true
                                val delta = (dx / w * dur).toDouble()
                                val orig = hit
                                var next = when (mode) {
                                    1 -> moveClip(orig, orig.startSec + delta, dur)
                                    2 -> trimClipStart(orig, orig.startSec + delta)
                                    else -> trimClip(orig, "end", orig.endSec + delta, dur)
                                }
                                if (tl.snapToBeats && tl.beats.isNotEmpty()) {
                                    next = when (mode) {
                                        1 -> {
                                            val s = snapToBeat(next.startSec, tl.beats).coerceIn(0.0, (dur - (orig.endSec - orig.startSec)).coerceAtLeast(0.0))
                                            next.copy(startSec = s, endSec = s + (orig.endSec - orig.startSec))
                                        }
                                        2 -> next.copy(startSec = snapToBeat(next.startSec, tl.beats).coerceIn(0.0, orig.endSec - 0.1))
                                        else -> next.copy(endSec = snapToBeat(next.endSec, tl.beats).coerceIn(orig.startSec + 0.1, dur))
                                    }
                                }
                                latestOnClipChange(next)
                                change.consume()
                            }
                        }
                    }
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawRoundRect(Color(0xFF191622), topLeft = Offset(0f, 0f), size = Size(w, h), cornerRadius = CornerRadius(14.dp.toPx()))
                // Song sections along the bottom.
                val bandTop = h * 0.76f
                val bandColors = listOf(Color(0xFF6FA8FF), Color(0xFFB18BFF), Color(0xFFFF8A5B))
                sections.forEach { s ->
                    val sx0 = (s.startSec / duration * w).toFloat().coerceIn(0f, w)
                    val sx1 = (s.endSec / duration * w).toFloat().coerceIn(0f, w)
                    val idx = if (s.energy < 0.34) 0 else if (s.energy < 0.67) 1 else 2
                    drawRect(bandColors[idx].copy(alpha = 0.24f), topLeft = Offset(sx0, bandTop), size = Size((sx1 - sx0).coerceAtLeast(1f), h - bandTop))
                    drawRect(bandColors[idx].copy(alpha = 0.85f), topLeft = Offset(sx0, bandTop), size = Size(1.5f, h - bandTop))
                }
                timeline.beats.forEach { b ->
                    val bx = (b.timeSec / duration * w).toFloat().coerceIn(0f, w)
                    drawLine(Cream.copy(alpha = 0.16f), Offset(bx, h * 0.05f), Offset(bx, bandTop), strokeWidth = 1.2f)
                }
                timeline.clips.sortedBy { it.layer }.forEach { clip ->
                    val cx0 = (clip.startSec / duration * w).toFloat().coerceIn(0f, w)
                    val cx1 = (clip.endSec / duration * w).toFloat().coerceIn(0f, w)
                    val top = h * 0.12f
                    val bottom = h * 0.70f
                    val rectW = (cx1 - cx0).coerceAtLeast(10f)
                    val base = if (clip.isVideo) Color(0xFF3E7CFF) else Color(0xFFFF6A3D)
                    val isSelected = clip.id == selectedClipId
                    drawRoundRect(base.copy(alpha = if (isSelected) 0.92f else 0.62f), topLeft = Offset(cx0, top), size = Size(rectW, bottom - top), cornerRadius = CornerRadius(8.dp.toPx()))
                    if (isSelected) drawRoundRect(Cream, topLeft = Offset(cx0, top), size = Size(rectW, bottom - top), cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(width = 2.dp.toPx()))
                    val handleW = 5.dp.toPx()
                    drawRoundRect(Cream.copy(alpha = if (isSelected) 0.95f else 0.6f), topLeft = Offset(cx0 + 2.dp.toPx(), top + 6.dp.toPx()), size = Size(handleW, (bottom - top) - 12.dp.toPx()), cornerRadius = CornerRadius(3.dp.toPx()))
                    drawRoundRect(Cream.copy(alpha = if (isSelected) 0.95f else 0.6f), topLeft = Offset(cx1 - handleW - 2.dp.toPx(), top + 6.dp.toPx()), size = Size(handleW, (bottom - top) - 12.dp.toPx()), cornerRadius = CornerRadius(3.dp.toPx()))
                    drawContext.canvas.nativeCanvas.drawText((if (clip.isVideo) "▶ " else "") + clip.name.take(16), cx0 + 10.dp.toPx(), top + 22.dp.toPx(), labelPaint)
                }
                val px = (playhead / duration * w).toFloat().coerceIn(0f, w)
                drawLine(Coral, Offset(px, 0f), Offset(px, h), strokeWidth = 2.4.dp.toPx())
                drawCircle(Cream, radius = 4.2.dp.toPx(), center = Offset(px, h * 0.06f))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("Drag a clip to move it  ·  drag its left or right edge to trim  ·  tap the song to move the playhead", style = MaterialTheme.typography.bodySmall, color = Faint)
    }
}

// ---------------- Tab 1 old: Media ----------------

@Composable
private fun MediaTab(
    vm: StudioViewModel, ui: StudioUiState, project: StudioProject,
    pickAudio: () -> Unit, pickArtwork: () -> Unit, onSaveBundle: () -> Unit, onOpenBundle: () -> Unit,
    onRequestCamera: () -> Unit, onImportAsr: () -> Unit, onImportAligner: () -> Unit,
) {
    SectionHead("01 / SOURCES", "Media & live layers", "Artwork is preserved byte-for-byte. Impasto, ripple and particle effects are additive layers over it.")
    SourceCard("AUDIO SIDECAR", ui.audioName ?: project.audioSidecarRef, true, "REPLACE", pickAudio)
    Spacer(Modifier.height(8.dp))
    SourceCard("SOURCE ARTWORK", ui.artworkName ?: project.sourceArtworkRef, true, "REPLACE", pickArtwork)
    Spacer(Modifier.height(8.dp))
    Text("artwork SHA-256  ${project.sourceArtworkSha256.take(20)}…  ·  ${project.layers.size} layers  ·  ${project.frameCount} frames", style = MaterialTheme.typography.labelSmall, color = Faint)

    Spacer(Modifier.height(22.dp))
    HorizontalDivider(color = Hairline)
    Spacer(Modifier.height(18.dp))
    SectionHead("CAMERA COMPOSITOR", "CameraX live stack", "Live frames feed the preview through the same camera shader. Offline export uses a captured snapshot with real feathered alpha when the camera blend mode is MASKED.")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(if (ui.cameraActive) "Stop camera" else "Start live camera", onClick = { if (ui.cameraActive) vm.stopCamera() else onRequestCamera() }, primary = !ui.cameraActive)
        ActionButton("Capture export snapshot", onClick = { vm.captureCameraSnapshot() }, enabled = ui.cameraActive)
    }
    if (ui.cameraError != null) {
        Spacer(Modifier.height(8.dp))
        Text(ui.cameraError, style = MaterialTheme.typography.bodySmall, color = Danger)
    }
    Spacer(Modifier.height(8.dp))
    Text(
        if (project.cameraSnapshotRef != null) "Export snapshot ready: ${project.cameraSnapshotRef}" else "No export snapshot yet. Live camera stays preview-only until you capture one.",
        style = MaterialTheme.typography.bodySmall, color = if (project.cameraSnapshotRef != null) Lime else Muted,
    )
    Spacer(Modifier.height(8.dp))
    Text("Tip: choose MASKED on the Camera warp layer for a feathered alpha composite, then capture the snapshot.", style = MaterialTheme.typography.bodySmall, color = Faint)

    Spacer(Modifier.height(22.dp))
    HorizontalDivider(color = Hairline)
    Spacer(Modifier.height(18.dp))
    SectionHead("PORTABLE PROJECT", "One format, two studios", "Save a .tsplat ZIP with studio-project.v1.json and every referenced asset. Open it in Web Studio or back here without losing layers, lyrics, timing or presets.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton("Save .tsplat", onSaveBundle, primary = true, modifier = Modifier.weight(1f))
        ActionButton("Open .tsplat", onOpenBundle, modifier = Modifier.weight(1f))
    }

    Spacer(Modifier.height(22.dp))
    HorizontalDivider(color = Hairline)
    Spacer(Modifier.height(18.dp))
    SectionHead("LOCAL SPEECH MODELS", "sherpa-onnx on device", "Import model folders once through the system picker. Files stay in app-private storage and run offline with the arm64 JNI engine. No audio leaves the phone.")
    ModelCard("SPEECH RECOGNIZER", ui.modelAsr?.summary ?: "No model installed", ui.modelAsr?.installed == true, "IMPORT MODEL FOLDER", onImportAsr, enabled = !ui.lyricsBusy)
    Spacer(Modifier.height(8.dp))
    ModelCard("FORCED ALIGNER", ui.modelAligner?.summary ?: "No aligner installed", ui.modelAligner?.installed == true, "IMPORT ALIGNER", onImportAligner, enabled = !ui.lyricsBusy)
    Spacer(Modifier.height(8.dp))
    Text("Recognizer: sherpa-onnx Whisper or transducer folder (encoder/decoder/tokens). Aligner: fa-model folder (meta.json, final.alimdl, tree, lexicon.txt). Without an aligner, word timestamps from the offline recognizer are used.", style = MaterialTheme.typography.bodySmall, color = Faint)
}

@Composable
private fun ModelCard(kicker: String, body: String, ready: Boolean, action: String, onClick: () -> Unit, enabled: Boolean) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, if (ready) Lime.copy(alpha = 0.3f) else Hairline)) {
        Column(Modifier.padding(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(kicker, style = MaterialTheme.typography.labelSmall, color = if (ready) Lime else Muted, modifier = Modifier.weight(1f))
                Text(if (ready) "READY" else "NOT INSTALLED", style = MaterialTheme.typography.labelSmall, color = if (ready) Lime else Coral)
            }
            Spacer(Modifier.height(4.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = Cream)
            Spacer(Modifier.height(10.dp))
            ActionButton(action, onClick, enabled = enabled)
        }
    }
}

// ---------------- Tab 2: Timeline ----------------

@Composable
private fun TimelineTab(vm: StudioViewModel, ui: StudioUiState, project: StudioProject, onPickClip: () -> Unit) {
    val timeline = com.tonesplat.studio.engine.ensureTimeline(project.timeline, project.durationSec)
    val duration = project.frameCount.toDouble() / project.fps
    SectionHead("02 / SONG", "Timeline & beat effects", "Stack beat effects, add text and stickers, and place photo clips on the song. Preview and export use the same shader graph, so the MP4 shows what you see.")
    Text("${timeline.effects.count { it.enabled }} effects on  ·  ${timeline.beats.size} beats  ·  ${timeline.overlays.size} overlays  ·  ${timeline.clips.size} clips", style = MaterialTheme.typography.labelSmall, color = Faint)

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(14.dp))
    Text("BEATS", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton("Find beats", { vm.detectTimelineBeats() }, primary = true, enabled = !ui.export.running)
        ActionButton("Add beat here", { vm.addTimelineBeatHere() }, enabled = !ui.export.running)
        ActionButton("Arrange clips", { vm.arrangeTimelineToBeats() }, enabled = timeline.clips.isNotEmpty() && !ui.export.running)
    }

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(14.dp))
    Text("PHOTO CLIPS", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton("Add photo at playhead", onPickClip, primary = true, enabled = !ui.export.running)
    }
    if (timeline.clips.isEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("No photo clips yet. The artwork and liquid mirror carry the song. Add a photo to lay it over a section.", style = MaterialTheme.typography.bodySmall, color = Faint)
    } else {
        timeline.clips.sortedBy { it.layer }.forEach { clip ->
            Spacer(Modifier.height(6.dp))
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, Hairline)) {
                Row(Modifier.padding(horizontal = 11.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(clip.name, style = MaterialTheme.typography.titleSmall, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${formatTime(clip.startSec)} – ${formatTime(clip.endSec)} · ${clip.transition.name}", style = MaterialTheme.typography.labelSmall, color = Muted)
                    }
                    TextButton(onClick = { vm.removeTimelineClip(clip.id) }, enabled = !ui.export.running) { Text("REMOVE", style = MaterialTheme.typography.labelSmall, color = Coral) }
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text("Video clips are not imported here. The live camera and its export snapshot stay on the Media tab.", style = MaterialTheme.typography.bodySmall, color = Faint)

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(14.dp))
    Text("STACKABLE EFFECTS — TAP TO ADD", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.tonesplat.studio.engine.EFFECT_LIBRARY.forEach { entry ->
            Pill("+ ${entry.label}", false, enabled = !ui.export.running) { vm.addTimelineEffect(entry.kind) }
        }
    }
    timeline.effects.forEach { fx ->
        val entry = com.tonesplat.studio.engine.EFFECT_LIBRARY.firstOrNull { it.kind == fx.kind }
        Spacer(Modifier.height(8.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, if (fx.enabled) Hairline else Hairline.copy(alpha = 0.45f))) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry?.label ?: fx.kind.name, style = MaterialTheme.typography.titleSmall, color = if (fx.enabled) Cream else Faint)
                        Text(entry?.hint ?: "", style = MaterialTheme.typography.bodySmall, color = Faint)
                    }
                    Switch(checked = fx.enabled, onCheckedChange = { checked -> vm.toggleTimelineEffect(fx.id, checked) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF1A0A05), checkedTrackColor = Coral, uncheckedThumbColor = Muted, uncheckedTrackColor = Hairline))
                }
                LabeledSlider("Intensity", fx.intensity.toFloat(), 0f..1f, "${"%.0f".format(fx.intensity * 100)}%") { v ->
                    vm.updateTimelineEffect(fx.id) { it.copy(intensity = v.toDouble()) }
                }
                LabeledSlider("Beat decay", fx.beatDecay.toFloat(), 0.5f..18f, "%.1f".format(fx.beatDecay)) { v ->
                    vm.updateTimelineEffect(fx.id) { it.copy(beatDecay = v.toDouble()) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("From here", false, enabled = !ui.export.running) { vm.spanTimelineEffect(fx.id, fromHere = true) }
                    Pill("Whole song", false, enabled = !ui.export.running) { vm.spanTimelineEffect(fx.id, fromHere = false) }
                    Pill("Remove", false, enabled = !ui.export.running) { vm.removeTimelineEffect(fx.id) }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(14.dp))
    Text("TEXT & STICKERS", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(8.dp))
    var overlayText by rememberSaveable { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = overlayText, onValueChange = { overlayText = it.take(60) }, singleLine = true, placeholder = { Text("Words on screen…", color = Faint) },
            modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp), textStyle = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        ActionButton("Add text", { vm.addTimelineOverlay(com.tonesplat.studio.engine.OverlayKind.text, overlayText); overlayText = "" }, primary = true, enabled = overlayText.isNotBlank() && !ui.export.running)
    }
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            com.tonesplat.studio.engine.OverlayKind.star to "Star",
            com.tonesplat.studio.engine.OverlayKind.bolt to "Bolt",
            com.tonesplat.studio.engine.OverlayKind.splat to "Splat",
            com.tonesplat.studio.engine.OverlayKind.ring to "Ring",
        ).forEach { (kind, label) ->
            Pill("+ $label", false, enabled = !ui.export.running) { vm.addTimelineOverlay(kind) }
        }
    }
    timeline.overlays.forEach { o ->
        Spacer(Modifier.height(6.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, Hairline)) {
            Row(Modifier.padding(horizontal = 11.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (o.kind == com.tonesplat.studio.engine.OverlayKind.text) "\"${o.text}\"" else o.kind.name, style = MaterialTheme.typography.bodySmall, color = Cream, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${formatTime(o.startSec)} · ${o.kind.name}", style = MaterialTheme.typography.labelSmall, color = Muted)
                TextButton(onClick = { vm.removeTimelineOverlay(o.id) }, enabled = !ui.export.running) { Text("REMOVE", style = MaterialTheme.typography.labelSmall, color = Coral) }
            }
        }
    }

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(14.dp))
    Text("EXPORT SHAPE & LENGTH", style = MaterialTheme.typography.labelSmall, color = Muted)
    Selector("Export shape", com.tonesplat.studio.engine.TIMELINE_EXPORT_PRESETS.map { it.id to it.label }, timeline.exportPresetId) { id -> vm.setTimelineExportPreset(id) }
    Selector(
        "Length",
        listOf(
            com.tonesplat.studio.engine.TimelineLengthMode.s15.name to "15 seconds",
            com.tonesplat.studio.engine.TimelineLengthMode.s30.name to "30 seconds",
            com.tonesplat.studio.engine.TimelineLengthMode.s60.name to "60 seconds",
            com.tonesplat.studio.engine.TimelineLengthMode.whole.name to "Whole song",
        ),
        timeline.lengthMode.name,
    ) { v -> vm.setTimelineLengthMode(com.tonesplat.studio.engine.TimelineLengthMode.valueOf(v)) }
    Spacer(Modifier.height(6.dp))
    Text("The whole song is ${"%.1f".format(duration)} s. A shorter length trims the exported MP4 only; the preview still plays the full song.", style = MaterialTheme.typography.bodySmall, color = Faint)
}

// ---------------- Tab 2: Style ----------------

@Composable
private fun StyleTab(vm: StudioViewModel, project: StudioProject) {
    val ui = vm.ui.value
    val timeline = ensureTimeline(project.timeline, project.durationSec)
    var presetName by rememberSaveable { mutableStateOf("") }
    var showLayers by rememberSaveable { mutableStateOf(false) }
    SectionHead("02 / STYLE", "Effects & looks", "Tap an effect to add it. Stack as many as you like: each one hits the beat in its own way. Presets change the base layers only.")
    Text("BEAT EFFECTS — TAP TO ADD", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.tonesplat.studio.engine.EFFECT_LIBRARY.forEach { entry ->
            Pill("+ ${entry.label}", false, enabled = !ui.export.running) { vm.addTimelineEffect(entry.kind) }
        }
    }
    timeline.effects.forEach { fx ->
        val entry = com.tonesplat.studio.engine.EFFECT_LIBRARY.firstOrNull { it.kind == fx.kind }
        Spacer(Modifier.height(8.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, if (fx.enabled) Hairline else Hairline.copy(alpha = 0.45f))) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry?.label ?: fx.kind.name, style = MaterialTheme.typography.titleSmall, color = if (fx.enabled) Cream else Faint)
                        Text(entry?.hint ?: "", style = MaterialTheme.typography.bodySmall, color = Faint)
                    }
                    Switch(checked = fx.enabled, onCheckedChange = { checked -> vm.toggleTimelineEffect(fx.id, checked) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF1A0A05), checkedTrackColor = Coral, uncheckedThumbColor = Muted, uncheckedTrackColor = Hairline))
                }
                LabeledSlider("Intensity", fx.intensity.toFloat(), 0f..1f, "${"%.0f".format(fx.intensity * 100)}%") { v ->
                    vm.updateTimelineEffect(fx.id) { it.copy(intensity = v.toDouble()) }
                }
                LabeledSlider("Beat decay", fx.beatDecay.toFloat(), 0.5f..18f, "%.1f".format(fx.beatDecay)) { v ->
                    vm.updateTimelineEffect(fx.id) { it.copy(beatDecay = v.toDouble()) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pill("From here", false, enabled = !ui.export.running) { vm.spanTimelineEffect(fx.id, fromHere = true) }
                    Pill("Whole song", false, enabled = !ui.export.running) { vm.spanTimelineEffect(fx.id, fromHere = false) }
                    Pill("Remove", false, enabled = !ui.export.running) { vm.removeTimelineEffect(fx.id) }
                }
            }
        }
    }

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
    Text("QUICK LOOKS", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        project.presets.forEach { preset ->
            Pill(preset.name, preset.id == project.activePresetId, enabled = !ui.export.running) { vm.choosePreset(preset.id) }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = presetName, onValueChange = { presetName = it.take(32) }, singleLine = true, placeholder = { Text("Look name", color = Faint) },
            modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp), textStyle = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(8.dp))
        ActionButton("Save look", { if (presetName.isNotBlank()) { vm.saveCurrentPreset(presetName); presetName = "" } }, enabled = presetName.isNotBlank() && !ui.export.running)
    }

    Spacer(Modifier.height(16.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
    ToggleLine("Base layers (advanced)", showLayers, { showLayers = it }, "Impasto, ripples, splats, particles, feedback, camera, lyrics and colour emission.")
    if (showLayers) {
        Spacer(Modifier.height(6.dp))
        project.layers.forEach { layer ->
            LayerCard(vm, layer)
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---------------- Help & files drawer ----------------

@Composable
private fun AttachmentRow(label: String, value: String, action: String, onClick: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Faint)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (action.isNotEmpty()) {
            OutlinedButton(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, Coral.copy(alpha = 0.7f)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 11.dp, vertical = 0.dp), modifier = Modifier.height(34.dp)) {
                Text(action.uppercase(), style = MaterialTheme.typography.labelSmall, color = if (enabled) Coral else Faint)
            }
        }
    }
}

@Composable
private fun GuideStep(number: String, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(Coral.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Text(number, style = MaterialTheme.typography.labelSmall, color = Coral)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Cream)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSheet(
    vm: StudioViewModel, ui: StudioUiState, project: StudioProject?,
    onDismiss: () -> Unit,
    onPickAudio: () -> Unit, onPickArtwork: () -> Unit, onPickPhoto: () -> Unit, onPickVideo: () -> Unit,
    onSaveBundle: () -> Unit, onOpenBundle: () -> Unit,
    onRequestCamera: () -> Unit, onImportAsr: () -> Unit, onImportAligner: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Panel, contentColor = Cream) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 28.dp)) {
            Text("HOW IT WORKS", style = MaterialTheme.typography.labelSmall, color = Coral)
            Spacer(Modifier.height(6.dp))
            GuideStep("1", "Add a song and a picture", "Tap Change audio and Change picture below. Your artwork stays as it is; effects sit on top.")
            GuideStep("2", "Build the video", "On the Create tab, tap Add video or Add photo. Drag a clip block to move it. Drag its edges to trim it. Tap the clip to zoom, fade it, bring it to front, or move it to the start or end.")
            GuideStep("3", "Pick a shape and render", "Choose 9:16 for Shorts, Reels or TikTok. Tap Render MP4 on the Export tab. The app checks every frame and the audio sync, then shows the file.")
            Spacer(Modifier.height(12.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
            Text("YOUR FILES", style = MaterialTheme.typography.labelSmall, color = Coral)
            Spacer(Modifier.height(4.dp))
            if (project == null) {
                Text("Add a song and a picture to start. You can also open a saved .tsplat project below.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(8.dp))
                ActionButton("Change audio", onPickAudio, primary = true)
                Spacer(Modifier.height(6.dp))
                ActionButton("Change picture", onPickArtwork)
            } else {
                val tl = ensureTimeline(project.timeline, project.durationSec)
                AttachmentRow("Song", ui.audioName ?: project.audioSidecarRef, "Change", onPickAudio, enabled = !ui.export.running)
                AttachmentRow("Picture", ui.artworkName ?: project.sourceArtworkRef, "Change", onPickArtwork, enabled = !ui.export.running)
                AttachmentRow("Video clips", "${tl.clips.count { it.isVideo }} on the timeline", "Add video", onPickVideo, enabled = !ui.export.running)
                AttachmentRow("Photo clips", "${tl.clips.count { !it.isVideo }} on the timeline", "Add photo", onPickPhoto, enabled = !ui.export.running)
                AttachmentRow(
                    "Camera snapshot",
                    if (project.cameraSnapshotRef != null) "Ready for export" else if (ui.cameraActive) "Camera is live" else "Not captured yet",
                    if (ui.cameraActive) "Capture" else "Start camera",
                    { if (ui.cameraActive) vm.captureCameraSnapshot() else onRequestCamera() },
                    enabled = !ui.export.running,
                )
                AttachmentRow("Lyrics", "${project.lyricsTrack.events.size} lines, ${project.lyricsTrack.events.sumOf { it.words.size }} words", "", {})
                if (ui.cameraError != null) Text(ui.cameraError!!, style = MaterialTheme.typography.bodySmall, color = Danger)
            }
            Spacer(Modifier.height(12.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
            Text("PROJECT FILE", style = MaterialTheme.typography.labelSmall, color = Coral)
            Spacer(Modifier.height(4.dp))
            Text("One .tsplat file holds the song, picture, clips, effects, lyrics and timing. Open it here or in Web Studio.", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Save .tsplat", onSaveBundle, primary = true, enabled = project != null, modifier = Modifier.weight(1f))
                ActionButton("Open .tsplat", onOpenBundle, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp)); HorizontalDivider(color = Hairline); Spacer(Modifier.height(12.dp))
            Text("VOICE MODELS (OPTIONAL, OFFLINE)", style = MaterialTheme.typography.labelSmall, color = Coral)
            Spacer(Modifier.height(4.dp))
            ModelCard("SPEECH RECOGNIZER", ui.modelAsr?.summary ?: "No model installed", ui.modelAsr?.installed == true, "IMPORT MODEL FOLDER", onImportAsr, enabled = !ui.lyricsBusy)
            Spacer(Modifier.height(8.dp))
            ModelCard("FORCED ALIGNER", ui.modelAligner?.summary ?: "No model installed", ui.modelAligner?.installed == true, "IMPORT ALIGNER", onImportAligner, enabled = !ui.lyricsBusy)
        }
    }
}

// ---------------- Tab 3: Presets ----------------

@Composable
private fun PresetsTab(vm: StudioViewModel, project: StudioProject) {
    var presetName by rememberSaveable { mutableStateOf("") }
    SectionHead("03 / LOOKS", "Preset deck", "Presets swap LayerModulation records only. Audio, artwork, lyrics, timing and GPU resources stay untouched while the renderer keeps running.")
    project.presets.forEach { preset ->
        val active = preset.id == project.activePresetId
        Surface(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable(enabled = !vm.ui.value.export.running) { vm.choosePreset(preset.id) },
            shape = RoundedCornerShape(16.dp),
            color = if (active) Color(0xFF2A1B1B) else Color(0xFF1B1725),
            border = BorderStroke(1.dp, if (active) Coral else Hairline),
        ) {
            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(preset.name, style = MaterialTheme.typography.titleMedium, color = Cream)
                        Spacer(Modifier.width(8.dp))
                        Text(if (preset.builtIn) "BUILT-IN" else "CUSTOM", style = MaterialTheme.typography.labelSmall, color = if (preset.builtIn) Faint else Lime)
                    }
                    Text(preset.layers.joinToString("  ·  ") { "${it.kind.name} ${"%.0f".format(it.intensity * 100)}" }.take(82), style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(if (active) "ACTIVE" else "APPLY", style = MaterialTheme.typography.labelSmall, color = if (active) Coral else Muted)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = Hairline)
    Spacer(Modifier.height(14.dp))
    Text("SAVE CURRENT LAYER STACK", style = MaterialTheme.typography.labelSmall, color = Muted)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = presetName, onValueChange = { presetName = it.take(32) }, singleLine = true, placeholder = { Text("Look name", color = Faint) },
            modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp), textStyle = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.width(8.dp))
        ActionButton("Save look", { if (presetName.isNotBlank()) { vm.saveCurrentPreset(presetName); presetName = "" } }, primary = true, enabled = presetName.isNotBlank())
    }
}

// ---------------- Tab 3: Layers ----------------

private fun paramRange(kind: EffectKind, key: String): ClosedFloatingPointRange<Float>? = when (kind) {
    EffectKind.impasto -> when (key) {
        "strength" -> 0f..1f; "lightAngle" -> -3.2f..3.2f; "ridge" -> 0.1f..2f; "displacement" -> 0f..0.06f; else -> null
    }
    EffectKind.ripples -> when (key) {
        "frequency" -> 4f..80f; "amplitude" -> 0f..0.06f; "centerX", "centerY" -> 0f..1f; "beatWarp" -> 0f..1f; else -> null
    }
    EffectKind.splat -> when (key) {
        "rings" -> 1f..6f; "width" -> 0.02f..0.2f; "amplitude" -> 0f..0.08f; "glow" -> 0f..1.5f; "frequency" -> 2f..20f; else -> null
    }
    EffectKind.particles -> when (key) {
        "density" -> 6f..64f; "speed" -> 0.1f..2f; "size" -> 0.001f..0.012f; "edgeGate" -> 0f..1f; else -> null
    }
    EffectKind.feedback -> when (key) {
        "zoom" -> 0f..0.04f; "swirl" -> -0.6f..0.6f; "decay" -> 0f..1f; "chroma" -> 0f..1f; else -> null
    }
    EffectKind.cameraWarp -> when (key) {
        "warp" -> 0f..0.08f; "opacity" -> 0f..1f; "feather" -> 0f..1f; "mirror" -> 0f..1f; else -> null
    }
    EffectKind.lyrics -> when (key) {
        "opacity" -> 0f..1f; "scale" -> 0.5f..2f; "highlight" -> 0f..1f; else -> null
    }
    EffectKind.colorEmission -> when (key) {
        "hueShift" -> -0.5f..0.5f; "saturation" -> 0.4f..1.8f; "contrast" -> 0.6f..1.6f; "glow" -> 0f..1.5f; "tintR", "tintG", "tintB" -> 0f..1f; else -> null
    }
}

@Composable
private fun LayersTab(vm: StudioViewModel, project: StudioProject) {
    SectionHead("04 / MODULATION", "Layer stack", "Each effect reads one LayerModulation record. Intensity, band source, blend mode, pin mask, flow speed, seed and export visibility are resolved once per frame — on WebGL2 and GLES3.")
    project.layers.forEach { layer ->
        LayerCard(vm, layer)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun LayerCard(vm: StudioViewModel, layer: LayerDefinition) {
    var open by rememberSaveable(layer.layerId) { mutableStateOf(layer.kind == EffectKind.impasto || layer.kind == EffectKind.ripples || layer.kind == EffectKind.lyrics) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(17.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, if (layer.enabled) Hairline else Hairline.copy(alpha = 0.45f))) {
        Column(Modifier.padding(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { open = !open }) {
                    Text(layer.name, style = MaterialTheme.typography.titleMedium, color = if (layer.enabled) Cream else Faint)
                    Text("${layer.kind.name.uppercase()}  ·  ${layer.bandSource.name}  ·  ${layer.blendMode.name}  ·  ${"%.0f".format(layer.intensity * 100)}%", style = MaterialTheme.typography.labelSmall, color = Muted)
                }
                Switch(checked = layer.enabled, onCheckedChange = { checked -> vm.updateLayer(layer.layerId) { it.copy(enabled = checked) } },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color(0xFF1A0A05), checkedTrackColor = Coral, uncheckedThumbColor = Muted, uncheckedTrackColor = Hairline))
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                LabeledSlider("Intensity", layer.intensity.toFloat(), 0f..1f, "${"%.0f".format(layer.intensity * 100)}%") { v ->
                    vm.updateLayer(layer.layerId) { it.copy(intensity = v.toDouble()) }
                }
                LabeledSlider("Flow speed", layer.flowSpeed.toFloat(), -0.5f..2f, "%.2f".format(layer.flowSpeed)) { v ->
                    vm.updateLayer(layer.layerId) { it.copy(flowSpeed = v.toDouble()) }
                }
                Selector("Band source", BandSource.entries.map { it.name to when (it) { BandSource.beatPhase -> "beat" else -> it.name } }, layer.bandSource.name) { v ->
                    vm.updateLayer(layer.layerId) { it.copy(bandSource = BandSource.valueOf(v)) }
                }
                Selector("Blend mode", BlendMode.entries.map { it.name to it.name }, layer.blendMode.name) { v ->
                    vm.updateLayer(layer.layerId) { it.copy(blendMode = BlendMode.valueOf(v)) }
                }
                Selector("Pin mask", listOf("none", "edges", "focal", "edgeFocal", "border").map { it to when (it) { "edgeFocal" -> "edge+focal"; else -> it } }, layer.pinMaskId.name) { v ->
                    vm.updateLayer(layer.layerId) { it.copy(pinMaskId = PinMaskId.valueOf(v)) }
                }
                ToggleLine("Visible in export", layer.exportVisible, { v -> vm.updateLayer(layer.layerId) { it.copy(exportVisible = v) } }, "Preview still shows it while editing.")
                if (layer.kind == EffectKind.lyrics) {
                    Selector("Overlay style", listOf("editorial", "bold", "minimal", "neon").map { it to it }, layer.text("style", "editorial")) { v ->
                        vm.setLyricsStyle(v)
                    }
                }
                Spacer(Modifier.height(4.dp))
                HorizontalDivider(color = Hairline)
                Spacer(Modifier.height(6.dp))
                Text("EFFECT PARAMETERS", style = MaterialTheme.typography.labelSmall, color = Faint)
                layer.params.forEach { (key, value) ->
                    val range = paramRange(layer.kind, key)
                    val v = layer.number(key, Double.NaN)
                    if (range != null && v.isFinite()) {
                        LabeledSlider(key.replaceFirstChar { it.uppercase() }, v.toFloat(), range, "%.3f".format(v)) { nv ->
                            vm.updateLayer(layer.layerId) { it.copy(params = it.params + jsonParams(key to nv.toDouble())) }
                        }
                    }
                }
                Text("layerId ${layer.layerId}  ·  seed ${layer.seed}  ·  pin ${layer.pinMaskId.name}", style = MaterialTheme.typography.labelSmall, color = Faint)
            } else {
                Spacer(Modifier.height(6.dp))
                Text("TAP TO EDIT MODULATION", style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.clickable { open = true })
            }
        }
    }
}

// ---------------- Tab 4: Lyrics ----------------

@Composable
private fun LyricsTab(vm: StudioViewModel, ui: StudioUiState, project: StudioProject, onPickLyrics: () -> Unit, onExportLrc: () -> Unit, onExportJson: () -> Unit) {
    val track = project.lyricsTrack
    val wordCount = track.events.sumOf { it.words.size }
    SectionHead("03 / PLAY-ALONG", "Lyrics & word highlight", "Decode audio → transcribe locally with sherpa-onnx → force-align when the fa-model is installed → word-level LRC/JSON events. The overlay is a removable lyric layer; exportVisible removes it from the MP4.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(Modifier.weight(1f), shape = RoundedCornerShape(14.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, Hairline)) {
            Column(Modifier.padding(12.dp)) {
                Text("TRACK", style = MaterialTheme.typography.labelSmall, color = Faint)
                Text("${track.events.size} lines", style = MaterialTheme.typography.titleMedium, color = Cream)
                Text("$wordCount timed words", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        Surface(Modifier.weight(1f), shape = RoundedCornerShape(14.dp), color = Color(0xFF1B1725), border = BorderStroke(1.dp, Hairline)) {
            Column(Modifier.padding(12.dp)) {
                Text("PIPELINE", style = MaterialTheme.typography.labelSmall, color = Faint)
                Text(if (track.events.isEmpty()) "Not generated" else "Aligned", style = MaterialTheme.typography.titleMedium, color = if (track.events.isNotEmpty()) Lime else Muted)
                Text("offset ${track.offsetMs.toInt()} ms", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    ToggleLine("Overlay enabled", track.enabled, vm::setLyricsEnabled, "Preview play-along and word highlight.")
    ToggleLine("Visible in export", track.exportVisible, vm::setLyricsExportVisible, "Burn the current word highlight into the MP4.")
    Selector("Overlay style", listOf("editorial", "bold", "minimal", "neon").map { it to it }, track.styleId, vm::setLyricsStyle)
    LabeledSlider("Timing offset", track.offsetMs.toFloat().coerceIn(-1500f, 1500f), -1500f..1500f, "${track.offsetMs.toInt()} ms") { v -> vm.setLyricsOffset(v.toDouble()) }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(if (ui.lyricsBusy) "Working…" else "Transcribe locally", { vm.transcribeLyrics() }, primary = true,
            enabled = !ui.lyricsBusy && ui.hasAudio && ui.modelAsr?.installed == true)
        ActionButton("Import LRC / JSON", onPickLyrics, enabled = !ui.lyricsBusy)
        ActionButton("Export LRC", onExportLrc, enabled = track.events.isNotEmpty())
        ActionButton("Export JSON", onExportJson, enabled = track.events.isNotEmpty())
        ActionButton("Clear", { vm.clearLyrics() }, enabled = track.events.isNotEmpty() && !ui.lyricsBusy)
    }
    if (ui.modelAsr?.installed != true) {
        Spacer(Modifier.height(8.dp))
        Text("Install a local speech model in Media first, or import an existing word-level LRC/JSON file.", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    if (ui.lyricsMessage != null) {
        Spacer(Modifier.height(8.dp))
        Text(ui.lyricsMessage, style = MaterialTheme.typography.bodySmall, color = Cyan)
    }
    if (ui.lyricsError != null) {
        Spacer(Modifier.height(8.dp))
        Text(ui.lyricsError, style = MaterialTheme.typography.bodySmall, color = Danger)
    }
    if (track.events.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = Hairline)
        Spacer(Modifier.height(10.dp))
        Text("TIMED EVENTS", style = MaterialTheme.typography.labelSmall, color = Faint)
        Spacer(Modifier.height(6.dp))
        track.events.take(40).forEachIndexed { index, event ->
            val active = track.enabled && ui.currentFrame.toDouble() / project.fps * 1000.0 - track.offsetMs in event.startMs..event.endMs
            Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp), shape = RoundedCornerShape(12.dp), color = if (active) Color(0xFF2B1B16) else Color(0xFF15121C), border = BorderStroke(1.dp, if (active) Coral.copy(alpha = 0.5f) else Hairline.copy(alpha = 0.5f))) {
                Row(Modifier.padding(horizontal = 11.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${"%02d".format(index + 1)}  ${formatMs(event.startMs)}", style = MaterialTheme.typography.labelSmall, color = if (active) Coral else Faint, modifier = Modifier.width(92.dp))
                    Text(event.text, style = MaterialTheme.typography.bodySmall, color = if (active) Cream else Muted, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("${event.words.size}w", style = MaterialTheme.typography.labelSmall, color = Faint)
                }
            }
        }
        if (track.events.size > 40) Text("+ ${track.events.size - 40} more lines in the project", style = MaterialTheme.typography.bodySmall, color = Faint, modifier = Modifier.padding(top = 6.dp))
    }
}

private fun formatMs(ms: Double): String {
    val s = (ms / 1000.0).toInt().coerceAtLeast(0)
    return "%d:%02d.%02d".format(s / 60, s % 60, ((ms % 1000) / 10).toInt().coerceIn(0, 99))
}

// ---------------- Tab 5: Export ----------------

@Composable
private fun ExportTab(vm: StudioViewModel, ui: StudioUiState, project: StudioProject, context: Context) {
    val ex = ui.export
    SectionHead("04 / RENDER", "Deterministic MP4 export", "Full audio is decoded to PCM, AudioFeatureFrame[] is precomputed, and frameIndex 0…N-1 steps at dt = 1/fps through the same shader graph as preview. MediaCodec encodes H.264 + AAC; MediaMuxer writes the MP4; MediaExtractor verifies every muxed frame timestamp and the frame count.")
    Text("OUTPUT FORMAT", style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.padding(bottom = 6.dp))
    Column(Modifier.fillMaxWidth()) {
        Selector("Resolution", listOf("1280x720" to "1280×720", "1920x1080" to "1920×1080", "1080x1920" to "1080×1920", "1080x1080" to "1080×1080"), "${project.exportSettings.width}x${project.exportSettings.height}") { v ->
            val (w, h) = v.split("x").let { it[0].toInt() to it[1].toInt() }
            vm.setExportSettings(w, h, project.fps, project.exportSettings.videoBitrate)
        }
        Selector("Frame rate", listOf("30" to "30 fps", "60" to "60 fps"), project.fps.toString()) { v ->
            vm.setExportSettings(project.exportSettings.width, project.exportSettings.height, v.toInt(), project.exportSettings.videoBitrate)
        }
        LabeledSlider("Video bitrate", (project.exportSettings.videoBitrate / 1_000_000f), 6f..24f, "${"%.0f".format(project.exportSettings.videoBitrate / 1_000_000f)} Mbps") { v ->
            vm.setExportSettings(project.exportSettings.width, project.exportSettings.height, project.fps, (v * 1_000_000).toInt())
        }
    }
    Spacer(Modifier.height(10.dp))
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF15121C), border = BorderStroke(1.dp, Hairline)) {
        Column(Modifier.padding(13.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("TIMELINE", style = MaterialTheme.typography.labelSmall, color = Faint)
                Text("${project.frameCount} frames  ·  ${"%.2f".format(project.frameCount.toDouble() / project.fps)} s", style = MaterialTheme.typography.labelSmall, color = Cream)
            }
            Spacer(Modifier.height(6.dp))
            Text("${project.exportSettings.width}×${project.exportSettings.height} @ ${project.fps} fps  ·  H.264 High  ·  AAC ${project.exportSettings.audioBitrate / 1000} kbps mono  ·  ${project.sampleRate} Hz", style = MaterialTheme.typography.bodySmall, color = Muted)
            Spacer(Modifier.height(6.dp))
            Text("Camera: ${if (project.cameraSnapshotRef != null) "snapshot baked from project" else "layer uses snapshot only; none captured"}  ·  Lyrics: ${if (project.lyricsTrack.enabled && project.lyricsTrack.exportVisible) "burned in" else "off"}  ·  Layers visible in export: ${project.layers.count { it.enabled && it.exportVisible }}/${project.layers.size}", style = MaterialTheme.typography.bodySmall, color = Faint)
        }
    }
    Spacer(Modifier.height(14.dp))
    if (ex.running) {
        val p = ex.progress
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color(0xFF1D1624), border = BorderStroke(1.dp, Coral.copy(alpha = 0.45f))) {
            Column(Modifier.padding(15.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(p?.stage ?: "Rendering…", style = MaterialTheme.typography.titleSmall, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("${((p?.fraction ?: 0f) * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = Coral)
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { (p?.fraction ?: 0f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(6.dp)), color = Coral, trackColor = Hairline)
                Spacer(Modifier.height(8.dp))
                Text("frame ${p?.frameIndex ?: 0} / ${p?.totalFrames ?: project.frameCount}  ·  elapsed ${"%.1f".format((p?.elapsedMs ?: 0) / 1000.0)} s  ·  ETA ${"%.0f".format(p?.etaSec ?: 0.0)} s", style = MaterialTheme.typography.labelSmall, color = Muted)
                Spacer(Modifier.height(10.dp))
                ActionButton("Cancel export", { vm.cancelExport() })
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("Render MP4", { vm.exportMp4() }, primary = true, enabled = ui.hasAudio && ui.hasArtwork && ui.busyMessage == null, modifier = Modifier.weight(1f))
            if (ex.result == null) ActionButton("Reset errors", { vm.clearExportError() }, enabled = ex.error != null)
        }
    }
    if (ex.error != null) {
        Spacer(Modifier.height(12.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Color(0xFF2A1419), border = BorderStroke(1.dp, Danger.copy(alpha = 0.55f))) {
            Column(Modifier.padding(13.dp)) {
                Text("RECOVERY · ${ex.errorStage ?: "EXPORT"}", style = MaterialTheme.typography.labelSmall, color = Danger)
                Spacer(Modifier.height(4.dp))
                Text(ex.error, style = MaterialTheme.typography.bodySmall, color = Cream)
                Spacer(Modifier.height(6.dp))
                Text("Nothing was substituted for the real renderer. Check the source audio, free storage, or choose a lower resolution, then retry. A partial MP4 is never accepted as finished.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(10.dp))
                ActionButton("Retry export", { vm.clearExportError(); vm.exportMp4() }, primary = true)
            }
        }
    }
    if (ex.result != null) {
        val r = ex.result
        Spacer(Modifier.height(12.dp))
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = Color(0xFF142017), border = BorderStroke(1.dp, Success.copy(alpha = 0.45f))) {
            Column(Modifier.padding(15.dp)) {
                Text("AUDIT PASSED", style = MaterialTheme.typography.labelSmall, color = Success)
                Spacer(Modifier.height(5.dp))
                Text("${r.width}×${r.height} · ${r.fps} fps · ${r.outputFrameCount} frames · ${"%.1f".format(r.durationMs / 1000.0)} s render", style = MaterialTheme.typography.titleMedium, color = Cream)
                Spacer(Modifier.height(6.dp))
                Text(r.audit.message, style = MaterialTheme.typography.bodySmall, color = Cream)
                Text("Submitted PTS vs muxed PTS matched for every frame. Audio track: ${r.audioTrackSamples} AAC packets, first PTS 0 µs.", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(4.dp))
                Text(r.file.absolutePath, style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("Save to Movies", { vm.saveExportToDownloads() }, primary = true, modifier = Modifier.weight(1f))
                    ActionButton("Share MP4", {
                        try {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", r.file)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(send, "Share finished MP4"))
                        } catch (_: Exception) {
                        }
                    }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Text("Frame rule  ptsUs = floor(frameIndex × 1 000 000 / fps). 180 s at 60 fps = exactly 10 800 frames. The audit reads the finished file back and fails loudly on any missing, extra, or shifted frame.", style = MaterialTheme.typography.bodySmall, color = Faint)
}
