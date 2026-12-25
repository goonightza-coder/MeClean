package com.meclean.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.meclean.app.R
import com.meclean.app.ui.Badge
import com.meclean.app.ui.agoText
import com.meclean.app.ui.gradientArc
import com.meclean.app.ui.scoreBadge
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.data.CatState
import com.meclean.app.data.formatBytes
import com.meclean.app.model.Category
import com.meclean.app.model.ScanPhase
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.PeopleViewModel
import com.meclean.app.face.PeoplePhase
import androidx.compose.material.icons.outlined.Face
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScreenBackground
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.clickableNoRipple
import com.meclean.app.ui.icon
import com.meclean.app.ui.label
import com.meclean.app.ui.theme.LocalPalette
import kotlinx.coroutines.delay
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
                Bullet(Icons.Outlined.Delete, "รูปและไฟล์เข้าถังขยะก่อน", "กู้คืนได้ภายใน 30 วัน ยกเว้นแคช ดาวน์โหลดไม่ครบ และโฟลเดอร์ว่าง ซึ่งลบทันที")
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

private fun readPerms(ctx: android.content.Context): Map<Category, Boolean> = mapOf(
    Category.IMAGE to Permissions.mediaGranted(ctx),
    Category.VIDEO to Permissions.videoGranted(ctx),
    Category.FILE to Permissions.filesGranted(ctx),
    Category.FOLDER to Permissions.filesGranted(ctx),
)

private val PinkArc = Color(0xFFFB7185)

/**
 * [onScan] gets the categories whose permission is granted. [onRequestPermission] opens the
 * runtime permission dialog (photos / videos, and documents on Android 10 and older).
 */
@Composable
fun HomeScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onScan: (Set<Category>) -> Unit,
    onOpenScanning: () -> Unit,
    onRequestPermission: () -> Unit,
    onClean: () -> Unit,
    people: PeopleViewModel,
    onPeople: () -> Unit,
) {
    val ctx = LocalContext.current
    val result by vm.result.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val counts by vm.mediaCounts.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val cs by vm.cleanSummary.collectAsStateWithLifecycle()
    val running = progress.phase != ScanPhase.IDLE && progress.phase != ScanPhase.DONE &&
        progress.phase != ScanPhase.CANCELLED && progress.phase != ScanPhase.ERROR

    var perms by remember { mutableStateOf(readPerms(ctx)) }
    OnResume {
        perms = readPerms(ctx)
        vm.refreshStorage()
        people.refresh()
    }

    TabScaffold(currentRoute = "home", onTab = onTab) {
        val p = LocalPalette.current
        val savable = result?.groups.orEmpty().sumOf { it.savableBytes }
        val total = storage.totalBytes
        val usedF = if (total > 0) (storage.usedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        val cleanF = if (total > 0) (savable.toFloat() / total.toFloat()).coerceIn(0f, usedF) else 0f
        val ready = Category.values().filter { it in settings.categories && perms[it] == true }

        // Sized from the real space left above the tab bar, so it fits without scrolling.
        // Scrolling stays as a fallback for very short screens or large system font sizes.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val h = maxHeight
            val ring = (h * 0.23f).coerceIn(108.dp, 180.dp)
            val small = h < 640.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = h)
                    .padding(horizontal = 20.dp, vertical = if (small) 8.dp else 14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(
                        painter = painterResource(R.drawable.logo_tile),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)),
                    )
                    Column {
                        Text("สวัสดี", color = p.muted, fontSize = 13.sp)
                        Text("MeClean", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(vertical = if (small) 4.dp else 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (small) 6.dp else 10.dp),
                ) {
                    Box(Modifier.size(ring), contentAlignment = Alignment.Center) {
                        val track = p.track
                        val ringColors = p.ringColors
                        Canvas(Modifier.fillMaxSize()) {
                            val stroke = 14.dp.toPx()
                            val inset = Offset(stroke / 2, stroke / 2)
                            val sz = Size(size.width - stroke, size.height - stroke)
                            val base = (usedF - cleanF).coerceAtLeast(0f)
                            gradientArc(base, ringColors, track, stroke, round = false)
                            if (cleanF > 0f) drawArc(PinkArc, -90f + 360f * base, 360f * cleanF, false, inset, sz, style = Stroke(stroke, cap = StrokeCap.Butt))
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("พื้นที่ว่าง", color = p.muted, fontSize = 13.sp)
                            Text(
                                if (total > 0) "${gb(storage.freeBytes)} GB" else "—",
                                color = p.text, fontSize = if (ring < 170.dp) 26.sp else 32.sp, fontWeight = FontWeight.Bold,
                            )
                            if (total > 0) Text("ใช้ ${gb(storage.usedBytes)} จาก ${gb(total)} GB", color = p.muted, fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        LegendDot(p.ringColors[1], "ใช้แล้ว")
                        LegendDot(PinkArc, if (savable > 0) "ล้างได้ ${formatBytes(savable)}" else "ล้างได้")
                        LegendDot(p.track, "ว่าง")
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val cats = Category.values().toList()
                    for (row in cats.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (c in row) {
                                val ok = perms[c] == true
                                val sub = when {
                                    !ok -> "ต้องเปิดสิทธิ์"
                                    c == Category.IMAGE && counts.first >= 0 -> "${thousands(counts.first)} รูป"
                                    c == Category.VIDEO && counts.second >= 0 -> "${thousands(counts.second)} คลิป"
                                    else -> "พร้อมสแกน"
                                }
                                CategoryCard(
                                    cat = c,
                                    subtitle = sub,
                                    ticked = ok && c in settings.categories,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (ok) {
                                        vm.toggleCategory(c)
                                    } else if (c == Category.IMAGE || c == Category.VIDEO) {
                                        onRequestPermission()
                                    } else if (!Permissions.openFilesSettings(ctx)) {
                                        onRequestPermission()
                                    }
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(top = if (small) 8.dp else 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (running) {
                        PrimaryButton("ดูความคืบหน้าการสแกน", onClick = onOpenScanning, modifier = Modifier.fillMaxWidth().height(54.dp))
                    } else {
                        PrimaryButton(
                            "สแกน ${ready.size} หมวด",
                            onClick = { onScan(ready.toSet()) },
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            enabled = ready.isNotEmpty(),
                        )
                    }
                    val last = vm.lastScanMs()
                    Text(
                        if (last > 0) "สแกนล่าสุด ${formatDate(last)} · ผลเดิมยังอยู่แม้ปิดแอป"
                        else "ยังไม่เคยสแกน · เลือกหมวดแล้วกดสแกน",
                        color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 1,
                    )
                    // Entry to "clean the phone" (orphans, installers, temp files, large files)
                    val cleanShape = RoundedCornerShape(16.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clip(cleanShape)
                            .background(p.card)
                            .border(BorderStroke(1.dp, p.cardBorder), cleanShape)
                            .clickable(onClick = onClean)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = p.accent, modifier = Modifier.size(24.dp))
                        Column(Modifier.weight(1f)) {
                            Text("ทำความสะอาดเครื่อง", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(
                                if (cs.score >= 0) {
                                    buildString {
                                        append("คะแนน ${cs.score} · ขยะสะสม ${formatBytes(cs.junkBytes)}")
                                        if (cs.cleanedMs > 0L) append(" · ล้างล่าสุด ${agoText(cs.cleanedMs)}")
                                    }
                                } else {
                                    "แอปที่ลบไปแล้ว · ไฟล์ติดตั้ง · แคช · โฟลเดอร์ว่าง"
                                },
                                color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (cs.score >= 0) {
                            Badge("${cs.score}", scoreBadge(cs.score), Color(0xFF1C1917))
                        }
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted, modifier = Modifier.size(22.dp))
                    }
                    PeopleRow(people, onPeople)
                }
            }
        }
    }
}

/** Entry to "คนในรูป". */
@Composable
private fun PeopleRow(vm: PeopleViewModel, onClick: () -> Unit) {
    val p = LocalPalette.current
    val on by vm.enabled.collectAsStateWithLifecycle()
    val data by vm.data.collectAsStateWithLifecycle()
    val pr by vm.progress.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (on && data.people.isNotEmpty()) {
            FaceStack(data.people.take(3).map { it.cover }, 34.dp)
        } else {
            Icon(Icons.Outlined.Face, contentDescription = null, tint = p.accent, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text("คนในรูป", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(
                when {
                    !on -> "แยกรูปตามใบหน้า ดูว่าใครอยู่ในรูปไหน"
                    pr.phase == PeoplePhase.FACES && pr.total > 0 -> "กำลังหาใบหน้า ${thousands(pr.done)} / ${thousands(pr.total)} รูป"
                    pr.running -> "กำลังแยกแต่ละคน"
                    !data.loaded -> "กำลังโหลด"
                    else -> "${data.people.size} คน" + if (data.questions.isNotEmpty()) " · มี ${data.questions.size} ข้อให้ยืนยัน" else ""
                },
                color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted, modifier = Modifier.size(22.dp))
    }
}

/** Decimal GB like the system Settings app (128 GB phone = 128). */
private fun gb(bytes: Long): String {
    val v = bytes / 1_000_000_000.0
    return if (v < 10.0) String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.0f", v)
}

private fun thousands(n: Int): String = String.format(Locale.US, "%,d", n)

@Composable
private fun LegendDot(color: Color, text: String) {
    val p = LocalPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Text(text, color = p.muted, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun CategoryCard(cat: Category, subtitle: String, ticked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(if (ticked) p.accentSoft else p.card)
            .border(BorderStroke(if (ticked) 1.5.dp else 1.dp, if (ticked) p.accent else p.cardBorder), shape)
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(cat.icon(), contentDescription = null, tint = p.accent, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(cat.label(), color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = p.muted, fontSize = 11.sp, maxLines = 1)
        }
        if (ticked) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, contentDescription = "เลือกอยู่", tint = if (p.dark) Color(0xFF052E1C) else Color.White, modifier = Modifier.size(14.dp))
            }
        } else {
            Box(Modifier.size(20.dp).clip(CircleShape).border(BorderStroke(1.5.dp, p.muted), CircleShape))
        }
    }
}

private fun formatDate(ms: Long): String =
    SimpleDateFormat("d MMM HH:mm", Locale("th", "TH")).format(Date(ms))

@Composable
fun ScanningScreen(vm: MainViewModel, onBackHome: () -> Unit, onFinished: () -> Unit) {
    val progress by vm.progress.collectAsStateWithLifecycle()
    val cats by vm.categoryProgress.collectAsStateWithLifecycle()
    val paused by vm.paused.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    val ctx = LocalContext.current
    LaunchedEffect(progress.phase) {
        when (progress.phase) {
            ScanPhase.DONE -> {
                progress.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
                onFinished()
            }
            ScanPhase.ERROR -> {
                Toast.makeText(ctx, "สแกนไม่สำเร็จ: ${progress.message ?: "ไม่ทราบสาเหตุ"}", Toast.LENGTH_LONG).show()
                onBackHome()
            }
            ScanPhase.CANCELLED, ScanPhase.IDLE -> onBackHome()
            else -> Unit
        }
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    val active = Category.values().filter { it in cats.keys }
        .ifEmpty { Category.values().filter { it in settings.categories } }
    val overall = if (active.isEmpty()) 0f else active.map { c ->
        val cp = cats[c]
        when {
            cp == null -> 0f
            cp.state == CatState.DONE || cp.state == CatState.FAILED -> 1f
            else -> cp.fraction.coerceIn(0f, 1f)
        }
    }.average().toFloat().coerceIn(0f, 1f)

    val startedAt = vm.scanStartedAtMs()
    val etaMin: Int? = if (overall >= 0.03f && startedAt > 0L && now > startedAt && !paused) {
        val elapsed = now - startedAt
        val remainingMs = elapsed * (1f - overall) / overall
        kotlin.math.ceil(remainingMs / 60_000.0).toInt().coerceAtLeast(1)
    } else null

    ScreenBackground {
        val p = LocalPalette.current
        // Fits the screen: the ring scales with the height, each category is one compact row and the
        // buttons are pinned to the bottom. The middle part scrolls only on very small screens / huge fonts.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val ringSize = (maxHeight * 0.26f).coerceIn(120.dp, 190.dp)
            val compact = maxHeight < 640.dp
            Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (paused) "หยุดชั่วคราว" else "กำลังสแกน", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("ปิดหน้านี้ได้ แอปสแกนต่อให้", color = p.muted, fontSize = 13.sp, maxLines = 1)
                    }
                    Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
                        val track = p.track
                        val arc = p.accent
                        Canvas(Modifier.fillMaxSize()) {
                            val stroke = 14.dp.toPx()
                            val inset = Offset(stroke / 2, stroke / 2)
                            val sz = Size(size.width - stroke, size.height - stroke)
                            drawArc(track, -90f, 360f, false, inset, sz, style = Stroke(stroke))
                            if (overall > 0f) drawArc(arc, -90f, 360f * overall, false, inset, sz, style = Stroke(stroke, cap = StrokeCap.Round))
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${(overall * 100).toInt()}%", color = p.text, fontSize = if (ringSize < 150.dp) 32.sp else 40.sp, fontWeight = FontWeight.Bold)
                            if (etaMin != null) Text("เหลือประมาณ $etaMin นาที", color = p.muted, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        for (c in Category.values()) {
                            val cp = cats[c]
                            val included = c in active
                            val frac = when {
                                cp == null -> 0f
                                cp.state == CatState.DONE -> 1f
                                else -> cp.fraction.coerceIn(0f, 1f)
                            }
                            val status = when {
                                !included || cp == null && cats.isNotEmpty() -> "ไม่ได้เลือก"
                                cp == null -> "รอ"
                                cp.state == CatState.WAITING -> "รอ"
                                cp.state == CatState.RUNNING ->
                                    if (cp.total > 0) "${cp.done}/${cp.total}" else "กำลังสแกน"
                                cp.state == CatState.DONE -> "เสร็จ · ${cp.groupsFound} กลุ่ม"
                                else -> "ผิดพลาด"
                            }
                            Column(Modifier.fillMaxWidth().padding(vertical = if (included) 6.dp else 3.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(c.icon(), contentDescription = null, tint = if (included) p.accent else p.muted.copy(alpha = 0.5f), modifier = Modifier.size(20.dp))
                                    Text(
                                        c.label(), color = if (included) p.text else p.muted.copy(alpha = 0.6f),
                                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f),
                                    )
                                    Text(status, color = if (included) p.muted else p.muted.copy(alpha = 0.6f), fontSize = 12.sp, maxLines = 1)
                                }
                                if (included) {
                                    Spacer(Modifier.height(5.dp))
                                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.track)) {
                                        if (frac > 0f) Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.accent))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlineButton(
                        if (paused) "สแกนต่อ" else "หยุดชั่วคราว",
                        onClick = { vm.setPaused(!paused) },
                        modifier = Modifier.weight(1f).height(52.dp),
                    )
                    OutlineButton(
                        "ยกเลิก",
                        onClick = {
                            vm.setPaused(false)
                            vm.cancelScan()
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                        danger = true,
                    )
                }
            }
        }
    }
}
