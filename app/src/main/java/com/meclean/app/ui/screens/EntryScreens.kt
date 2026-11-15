package com.meclean.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.data.formatBytes
import com.meclean.app.model.MatchKind
import com.meclean.app.model.ScanPhase
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.clickableNoRipple
import com.meclean.app.ui.theme.LocalPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PermissionScreen(onAllow: () -> Unit, onLater: () -> Unit) {
    ScreenBackground {
        val p = LocalPalette.current
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(40.dp))
            GlassCard(corner = 32.dp, padding = 0.dp, modifier = Modifier.size(112.dp)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = p.accent, modifier = Modifier.size(56.dp))
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "อนุญาตให้ MeClean\nเข้าถึงรูปภาพ",
                color = p.text, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text("เพื่อหารูปซ้ำและช่วยคุณคืนพื้นที่เก็บข้อมูล", color = p.muted, fontSize = 15.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            GlassCard(modifier = Modifier.fillMaxWidth(), corner = 22.dp, padding = 18.dp) {
                Bullet(Icons.Outlined.Lock, "ทำงานในเครื่องทั้งหมด", "ไม่อัปโหลดรูปขึ้นอินเทอร์เน็ต")
                Spacer(Modifier.height(16.dp))
                Bullet(Icons.Outlined.Delete, "ลบเข้าถังขยะก่อนเสมอ", "กู้คืนได้ภายใน 30 วัน และมีปุ่มเลิกทำ")
                Spacer(Modifier.height(16.dp))
                Bullet(Icons.Outlined.CheckCircle, "คุณเป็นคนยืนยันทุกครั้ง", "แอปแค่แนะนำ ไม่ลบเองโดยไม่ถาม")
            }
            Spacer(Modifier.height(28.dp))
            PrimaryButton("อนุญาต", onClick = onAllow, modifier = Modifier.fillMaxWidth().height(56.dp))
            Spacer(Modifier.height(8.dp))
            Text(
                "ไว้ทีหลัง",
                color = p.muted, fontSize = 15.sp,
                modifier = Modifier.padding(12.dp).clickableNoRipple(onLater),
            )
        }
    }
}

@Composable
private fun Bullet(icon: ImageVector, title: String, sub: String) {
    val p = LocalPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = p.accent, modifier = Modifier.size(24.dp))
        Column {
            Text(title, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = p.muted, fontSize = 13.sp)
        }
    }
}

@Composable
fun HomeScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onScan: () -> Unit,
    onOpenScanning: () -> Unit,
) {
    val result by vm.result.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val trashItems by vm.trashItems.collectAsStateWithLifecycle()
    val running = progress.phase != ScanPhase.IDLE && progress.phase != ScanPhase.DONE &&
        progress.phase != ScanPhase.CANCELLED && progress.phase != ScanPhase.ERROR

    TabScaffold(currentRoute = "home", onTab = onTab) {
        val p = LocalPalette.current
        val groups = result?.groups.orEmpty()
        val savable = groups.sumOf { it.savableBytes }
        val totalBytes = result?.totalBytes ?: 0L
        val frac = if (totalBytes > 0) (savable.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

        // Sized from the real space left above the tab bar, so it fits without scrolling.
        // Scrolling stays as a fallback for very short screens or large system font sizes.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val h = maxHeight
            val ring = (h * 0.34f).coerceIn(140.dp, 210.dp)
            val small = h < 640.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = h)
                    .padding(horizontal = 22.dp, vertical = if (small) 8.dp else 14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("สวัสดี", color = p.muted, fontSize = 13.sp)
                    Text("MeClean", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Column(
                    Modifier.fillMaxWidth().padding(vertical = if (small) 6.dp else 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (small) 8.dp else 12.dp),
                ) {
                    Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
                        val track = p.track
                        val arc = p.accent
                        Canvas(Modifier.fillMaxSize()) {
                            val stroke = 14.dp.toPx()
                            val inset = Offset(stroke / 2, stroke / 2)
                            val sz = Size(size.width - stroke, size.height - stroke)
                            drawArc(track, -90f, 360f, false, inset, sz, style = Stroke(stroke))
                            if (frac > 0f) drawArc(arc, -90f, 360f * frac, false, inset, sz, style = Stroke(stroke, cap = StrokeCap.Round))
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (result == null) "ยังไม่ได้สแกน" else "ล้างได้ประมาณ", color = p.muted, fontSize = 13.sp)
                            Text(
                                if (result == null) "—" else formatBytes(savable),
                                color = p.text, fontSize = if (ring < 180.dp) 28.sp else 36.sp, fontWeight = FontWeight.Bold,
                            )
                            if (result != null) Text("จาก ${formatBytes(totalBytes)} ที่สแกน", color = p.muted, fontSize = 12.sp)
                        }
                    }
                    if (running) {
                        PrimaryButton("ดูความคืบหน้าการสแกน", onClick = onOpenScanning, modifier = Modifier.fillMaxWidth().height(54.dp))
                    } else {
                        PrimaryButton("สแกนรูปซ้ำ", onClick = onScan, modifier = Modifier.fillMaxWidth().height(54.dp))
                    }
                    val last = vm.lastScanMs()
                    Text(
                        if (last > 0) "สแกนล่าสุด ${formatDate(last)} · ${vm.lastScanImages()} รูป" else "ยังไม่เคยสแกน",
                        color = p.muted, fontSize = 12.sp,
                    )
                }
                val exact = groups.filter { it.kind == MatchKind.EXACT }
                val similar = groups.filter { it.kind == MatchKind.SIMILAR || it.kind == MatchKind.AI_SIMILAR }
                val blurry = groups.filter { it.kind == MatchKind.BLURRY }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatCard("ซ้ำตรงกัน", exact.size.toString(), formatBytes(exact.sumOf { it.savableBytes }), Modifier.weight(1f))
                        StatCard("คล้ายกัน", similar.size.toString(), formatBytes(similar.sumOf { it.savableBytes }), Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatCard("ภาพเบลอ/มืด", blurry.size.toString(), formatBytes(blurry.sumOf { it.savableBytes }), Modifier.weight(1f))
                        StatCard("ถังขยะ", trashItems.size.toString(), formatBytes(trashItems.sumOf { it.sizeBytes }), Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, sub: String, modifier: Modifier) {
    val p = LocalPalette.current
    GlassCard(modifier = modifier, corner = 18.dp, padding = 12.dp) {
        Text(label, color = p.muted, fontSize = 12.sp, maxLines = 1)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(value, color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(sub, color = p.accent, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 6.dp, bottom = 3.dp))
        }
    }
}

private fun formatDate(ms: Long): String =
    SimpleDateFormat("d MMM HH:mm", Locale("th", "TH")).format(Date(ms))

@Composable
fun ScanningScreen(vm: MainViewModel, onBackHome: () -> Unit, onFinished: () -> Unit) {
    val progress by vm.progress.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val aiAvailable by vm.aiAvailable.collectAsStateWithLifecycle()

    val ctx = LocalContext.current
    LaunchedEffect(progress.phase) {
        when (progress.phase) {
            ScanPhase.DONE -> onFinished()
            ScanPhase.ERROR -> {
                Toast.makeText(ctx, "สแกนไม่สำเร็จ: ${progress.message ?: "ไม่ทราบสาเหตุ"}", Toast.LENGTH_LONG).show()
                onBackHome()
            }
            ScanPhase.CANCELLED, ScanPhase.IDLE -> onBackHome()
            else -> Unit
        }
    }

    val aiOn = settings.aiEnabled && aiAvailable
    val steps = buildList {
        add(ScanPhase.READING_METADATA to "อ่านข้อมูลไฟล์ (metadata)")
        add(ScanPhase.HASHING to "Hash หาซ้ำเป๊ะ")
        add(ScanPhase.PERCEPTUAL to "คำนวณความคล้าย (pHash / dHash)")
        if (aiOn) add(ScanPhase.AI to "AI เทียบเนื้อหารูป")
        add(ScanPhase.BLUR to "ตรวจภาพเบลอ / มืด")
        add(ScanPhase.GROUPING to "จัดกลุ่มและเลือกรูปที่ควรเก็บ")
    }
    val idx = steps.indexOfFirst { it.first == progress.phase }
    val phaseFrac = if (progress.total > 0) (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) else 0f
    val overall = if (idx < 0) 0f else ((idx + phaseFrac) / steps.size).coerceIn(0f, 1f)

    ScreenBackground {
        val p = LocalPalette.current
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("กำลังสแกนรูปภาพ", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("ปิดแอปได้ ระบบจะสแกนต่อเบื้องหลัง", color = p.muted, fontSize = 13.sp)
            }
            Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
                val track = p.track
                val arc = p.accent
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 16.dp.toPx()
                    val inset = Offset(stroke / 2, stroke / 2)
                    val sz = Size(size.width - stroke, size.height - stroke)
                    drawArc(track, -90f, 360f, false, inset, sz, style = Stroke(stroke))
                    if (overall > 0f) drawArc(arc, -90f, 360f * overall, false, inset, sz, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${(overall * 100).toInt()}%", color = p.text, fontSize = 44.sp, fontWeight = FontWeight.Bold)
                    if (progress.total > 0) Text("${progress.done} / ${progress.total} รูป", color = p.muted, fontSize = 13.sp)
                }
            }
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("พบแล้วตอนนี้", color = p.muted, fontSize = 13.sp)
                        Text("${progress.groupsFound} กลุ่ม", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("ล้างได้ประมาณ", color = p.muted, fontSize = 13.sp)
                        Text(formatBytes(progress.savableBytes), color = p.accent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                steps.forEachIndexed { i, (_, label) ->
                    val done = idx > i
                    val active = idx == i
                    Row(
                        modifier = Modifier.padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (done) Icons.Outlined.CheckCircle else Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = if (done || active) p.accent else p.muted,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            label,
                            color = if (done || active) p.text else p.muted,
                            fontSize = 14.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            OutlineButton("ยกเลิกการสแกน", onClick = { vm.cancelScan() }, modifier = Modifier.fillMaxWidth().height(56.dp), danger = true)
            Spacer(Modifier.width(1.dp))
        }
    }
}
