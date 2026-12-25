package com.meclean.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.clean.CleanItem
import com.meclean.app.clean.CleanKind
import com.meclean.app.clean.pickedItems
import com.meclean.app.clean.recommendedBytes
import com.meclean.app.data.formatBytes
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.ScoreRing
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.theme.LocalPalette

fun CleanKind.title(): String = when (this) {
    CleanKind.ORPHAN -> "แอปที่ลบไปแล้ว"
    CleanKind.UNKNOWN -> "ไม่รู้ว่าเป็นของแอปไหน"
    CleanKind.APK -> "ไฟล์ติดตั้ง (.apk)"
    CleanKind.TEMP -> "ไฟล์ชั่วคราวและแคช"
    CleanKind.EMPTY -> "โฟลเดอร์ว่าง"
    CleanKind.OLD -> "ดาวน์โหลดเก่าและไฟล์สำรอง"
    CleanKind.LARGE -> "ไฟล์ใหญ่"
}

private fun CleanKind.note(): String = when (this) {
    CleanKind.ORPHAN -> "เลือกให้เฉพาะโฟลเดอร์ที่ไม่มีรูป วิดีโอ หรือเอกสาร · ตรวจกับรายชื่อแอปทั้งหมดแล้ว"
    CleanKind.UNKNOWN -> "ไม่เลือกให้ · ไม่มีอะไรเปลี่ยนมา 6 เดือน อาจเป็นข้อมูลของคุณ ตรวจก่อนลบ"
    CleanKind.APK -> "เลือกให้เฉพาะแอปที่ติดตั้งรุ่นเดียวกันหรือใหม่กว่าแล้ว"
    CleanKind.TEMP -> "เลือกให้ · แคชและดาวน์โหลดไม่ครบลบถาวร ส่วน log .tmp LOST.DIR และแคชที่มีรูป/เอกสารเข้าถังขยะ"
    CleanKind.EMPTY -> "เลือกให้ · ไม่มีไฟล์ข้างใน ลบถาวรทันที เครื่องเป็นระเบียบ"
    CleanKind.OLD -> "ไม่เลือกให้ · ดาวน์โหลดเก่ากว่า 3 เดือน และไฟล์ .bak .old"
    CleanKind.LARGE -> "ไม่เลือกให้ · 50 ไฟล์ที่ใหญ่ที่สุด ดูแล้วเลือกเอง"
}

private fun CleanKind.warn(): Boolean = this == CleanKind.UNKNOWN

@Composable
private fun warnColor(): Color {
    val p = LocalPalette.current
    return if (p.dark) Color(0xFFFCD34D) else Color(0xFF854D0E)
}

@Composable
fun BackHeader(title: String, subtitle: String, onBack: () -> Unit, picture: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier
                .size(44.dp)
                .clip(shape)
                .background(p.card)
                .border(BorderStroke(1.dp, p.cardBorder), shape)
                .clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "ย้อนกลับ", tint = p.text)
        }
        picture()
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 0 = none ticked, 1 = some, 2 = all. */
@Composable
private fun TickBox(state: Int, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(7.dp)
    val on = state > 0
    Box(
        modifier
            .size(24.dp)
            .clip(shape)
            .background(if (on) p.accent else Color.Transparent)
            .border(BorderStroke(1.5.dp, if (on) p.accent else p.muted), shape),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (p.dark) Color(0xFF052E1C) else Color.White
        if (state == 2) Icon(Icons.Rounded.Check, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        if (state == 1) Icon(Icons.Rounded.Remove, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

// =========================================================================================
// overview
// =========================================================================================

@Composable
fun CleanScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
    onSection: (CleanKind) -> Unit,
    onApps: () -> Unit,
) {
    val ctx = LocalContext.current
    val p = LocalPalette.current
    val st by vm.clean.collectAsStateWithLifecycle()
    val sel by vm.cleanSelected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(Permissions.filesGranted(ctx)) }
    OnResume {
        granted = Permissions.filesGranted(ctx)
        vm.refreshApps()
    }

    // first visit with permission: start scanning right away
    LaunchedEffect(granted) {
        if (granted && st.result == null && !st.running && st.error == null) vm.startCleanScan()
    }

    val result = st.result
    val items = result?.items ?: emptyList()
    val recBytes = result?.recommendedBytes() ?: 0L
    val recIds = items.filter { it.recommended }.map { it.id }.toSet()
    // a ticked folder already contains ticked items inside it: count each byte once
    val selectedItems = remember(items, sel) { pickedItems(items, sel) }
    val selectedBytes = selectedItems.sumOf { it.sizeBytes }
    val onlyRecommended = sel == recIds
    var confirmClean by remember { mutableStateOf(false) }

    TabScaffold(currentRoute = "home", onTab = onTab) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader(
                "ทำความสะอาด",
                when {
                    !granted -> "ต้องเปิดสิทธิ์เข้าถึงไฟล์ทั้งหมด"
                    st.running -> "กำลังสแกน..."
                    result != null -> "สแกนเสร็จ · ล้างได้ ${formatBytes(recBytes)}"
                    else -> "แอปที่ลบไปแล้ว · ไฟล์ติดตั้ง · แคช · โฟลเดอร์ว่าง"
                },
                onBack,
            )

            when {
                !granted -> Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("ต้องเปิดสิทธิ์ \"เข้าถึงไฟล์ทั้งหมด\"", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "ใช้หาโฟลเดอร์ของแอปที่ลบไปแล้ว ไฟล์ติดตั้ง แคช และโฟลเดอร์ว่าง แอปไม่ส่งข้อมูลออกนอกเครื่อง",
                            color = p.muted, fontSize = 13.sp,
                        )
                    }
                    PrimaryButton(
                        "เปิดสิทธิ์",
                        onClick = { if (!Permissions.openFilesSettings(ctx)) onRequestPermission() },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    )
                }

                st.running -> Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = p.accent)
                            Text(
                                if (st.total > 0) "กำลังสแกน ${st.done}/${st.total} โฟลเดอร์" else "กำลังเริ่มสแกน",
                                color = p.text, fontSize = 14.sp,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        // Read once here: the lambda below runs later (draw / accessibility), when the
                        // state may already be reset to 0/0 -> NaN, which crashes the app.
                        val total = st.total
                        val fraction = if (total > 0) (st.done.toFloat() / total.toFloat()) else 0f
                        val safe = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
                        if (total > 0) {
                            LinearProgressIndicator(
                                progress = { safe },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = p.accent,
                                trackColor = p.track,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                color = p.accent,
                                trackColor = p.track,
                            )
                        }
                    }
                    OutlineButton("ยกเลิก", onClick = { vm.cancelCleanScan() }, modifier = Modifier.fillMaxWidth().height(50.dp), danger = true)
                }

                result == null -> Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (st.error != null) NoteBox("สแกนไม่สำเร็จ: ${st.error}", Modifier.fillMaxWidth())
                    PrimaryButton("เริ่มสแกน", onClick = { vm.startCleanScan() }, modifier = Modifier.fillMaxWidth().height(52.dp))
                }

                else -> LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    item(key = "score") {
                        val now = vm.scoreFor(recBytes)
                        val after = vm.scoreFor(0L)
                        GlassCard(Modifier.fillMaxWidth(), padding = 12.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                ScoreRing(now, "คะแนน", 100.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (recBytes > 0) "ขยะสะสม ${formatBytes(recBytes)}" else "เครื่องสะอาดดีแล้ว",
                                        color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                    )
                                    if (recBytes > 0) {
                                        Text(
                                            "แคชและไฟล์ชั่วคราวลบถาวรทันที ที่เหลือเข้าถังขยะ 30 วัน",
                                            color = p.muted, fontSize = 12.sp,
                                        )
                                    }
                                    if (after > now) Text("คะแนนหลังล้างประมาณ $after", color = p.muted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    item(key = "cta") {
                        val text = when {
                            selectedItems.isEmpty() -> "ไม่มีรายการที่เลือก"
                            onlyRecommended -> "ล้างทั้งหมดที่แนะนำ · ${formatBytes(selectedBytes)}"
                            else -> "ล้างที่เลือก (${selectedItems.size}) · ${formatBytes(selectedBytes)}"
                        }
                        PrimaryButton(
                            text,
                            onClick = { confirmClean = true },
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            enabled = selectedItems.isNotEmpty() && !busy,
                        )
                    }
                    if (!onlyRecommended && recIds.isNotEmpty()) {
                        item(key = "rec") {
                            Text(
                                "กลับไปเลือกเฉพาะที่แนะนำ",
                                color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().clickable { vm.selectRecommendedClean() }.padding(6.dp),
                            )
                        }
                    }
                    item(key = "apps") {
                        val list = apps.apps
                        val sub = when {
                            !apps.hasAccess -> "ดูแอปที่กินพื้นที่และไม่ได้ใช้นาน"
                            list == null -> "กำลังอ่านขนาดแอป..."
                            else -> {
                                val idle = list.count { System.currentTimeMillis() - it.lastUsedMs > IDLE_MS }
                                "ไม่ได้ใช้นาน $idle แอป · แคชรวม ${formatBytes(list.sumOf { it.cacheBytes.coerceAtLeast(0L) })}"
                            }
                        }
                        NavRow(Icons.Rounded.Apps, "แอปในเครื่อง", sub, onApps)
                    }
                    for (kind in CleanKind.values()) {
                        val list = items.filter { it.kind == kind }
                        if (list.isEmpty()) continue
                        item(key = "k_" + kind.name) {
                            val n = list.count { it.id in sel }
                            SectionRow(
                                kind = kind,
                                count = list.size,
                                bytes = list.sumOf { it.sizeBytes },
                                tick = if (n == 0) 0 else if (n == list.size) 2 else 1,
                                onTick = { vm.setKindSelected(kind, n < list.size) },
                                onOpen = { onSection(kind) },
                            )
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "empty") {
                            GlassCard(Modifier.fillMaxWidth()) {
                                Text("ไม่พบไฟล์ที่ควรล้าง เครื่องสะอาดดีแล้ว", color = p.text, fontSize = 14.sp)
                            }
                        }
                    }
                    item(key = "cache") {
                        GlassCard(Modifier.fillMaxWidth(), padding = 12.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("แคชของแอป MeClean", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        formatBytes(result.appCacheBytes) + " · แคชของแอปอื่นล้างได้ที่ \"แอปในเครื่อง\"",
                                        color = p.muted, fontSize = 11.sp,
                                    )
                                }
                                OutlineButton(
                                    "ล้าง",
                                    onClick = { vm.clearAppCache() },
                                    modifier = Modifier.heightIn(min = 40.dp),
                                    enabled = result.appCacheBytes > 0L,
                                )
                            }
                        }
                    }
                    item(key = "rescan") {
                        Text(
                            "สแกนใหม่",
                            color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().clickable { vm.startCleanScan() }.padding(6.dp),
                        )
                    }
                    item(key = "limits") {
                        Text(
                            "แคช ไฟล์ชั่วคราว และโฟลเดอร์ว่างลบถาวร · อย่างอื่นเข้าถังขยะ กู้คืนได้ 30 วัน · Android/data และ Android/obb สแกนไม่ได้ (ข้อจำกัดของ Android)",
                            color = p.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
    if (confirmClean) {
            ConfirmCleanDialog(selectedItems, items, onDismiss = { confirmClean = false }) {
                confirmClean = false
                vm.moveCleanToTrash()
            }
        }
}

/** Says exactly what is deleted for good and what can be restored, before anything happens. */
@Composable
private fun ConfirmCleanDialog(picked: List<CleanItem>, all: List<CleanItem>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val gone = picked.filter { it.regenerable }
    val trash = picked.filter { !it.regenerable }
    // items also listed on their own that go along with the ticked folder around them
    val along = remember(picked, all) {
        val dirs = picked.filter { it.isDir }.map { it.path.trimEnd('/') }.toHashSet()
        if (dirs.isEmpty()) 0 else all.count { item ->
            var up = item.path.trimEnd('/').substringBeforeLast('/', "")
            while (up.isNotEmpty() && up !in dirs) up = up.substringBeforeLast('/', "")
            up.isNotEmpty()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ล้าง ${picked.size} รายการ?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (gone.isNotEmpty()) {
                    Column {
                        Text("ลบถาวรทันที ${gone.size} รายการ (${formatBytes(gone.sumOf { it.sizeBytes })})", fontWeight = FontWeight.SemiBold)
                        Text("แคช ดาวน์โหลดไม่ครบ โฟลเดอร์ว่าง · กู้คืนไม่ได้", fontSize = 13.sp)
                    }
                }
                if (trash.isNotEmpty()) {
                    Column {
                        Text("เข้าถังขยะ ${trash.size} รายการ (${formatBytes(trash.sumOf { it.sizeBytes })})", fontWeight = FontWeight.SemiBold)
                        Text("กู้คืนได้ 30 วัน", fontSize = 13.sp)
                    }
                }
                if (along > 0) {
                    Text("รวมอีก $along รายการที่อยู่ข้างในโฟลเดอร์ที่เลือก", fontSize = 13.sp, color = warnColor())
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("ล้าง") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("ยกเลิก") } },
    )
}

private const val IDLE_MS = 30L * 86_400_000L

@Composable
private fun NavRow(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = p.accent2, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
    }
}

@Composable
private fun SectionRow(kind: CleanKind, count: Int, bytes: Long, tick: Int, onTick: () -> Unit, onOpen: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // the box has its own 48dp touch target: tick the whole kind without opening it
        Box(
            Modifier.size(52.dp).clickable(role = Role.Checkbox, onClick = onTick),
            contentAlignment = Alignment.Center,
        ) { TickBox(tick) }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                "${kind.title()} · $count",
                color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                kind.note(),
                color = if (kind.warn()) warnColor() else p.muted,
                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(formatBytes(bytes), color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.muted)
    }
}

// =========================================================================================
// one kind
// =========================================================================================

@Composable
fun CleanSectionScreen(vm: MainViewModel, kind: CleanKind, onTab: (String) -> Unit, onBack: () -> Unit) {
    val p = LocalPalette.current
    val st by vm.clean.collectAsStateWithLifecycle()
    val sel by vm.cleanSelected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val peek by vm.peek.collectAsStateWithLifecycle()
    val list = st.result?.items?.filter { it.kind == kind } ?: emptyList()
    val picked = list.filter { it.id in sel }
    val allOn = list.isNotEmpty() && picked.size == list.size
    val instant = kind == CleanKind.TEMP || kind == CleanKind.EMPTY
    var confirm by remember { mutableStateOf(false) }

    TabScaffold(currentRoute = "home", onTab = onTab) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            BackHeader(
                kind.title(),
                "${list.size} รายการ · ${formatBytes(list.sumOf { it.sizeBytes })} · เลือกแล้ว ${picked.size}",
                onBack,
            )
            Text(
                kind.note(),
                color = if (kind.warn()) warnColor() else p.muted, fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
            ) {
                items(list, key = { it.id }) { item ->
                    CleanRow(
                        item,
                        selected = item.id in sel,
                        onToggle = { vm.toggleClean(item.id) },
                        onPeek = if (item.isDir && kind != CleanKind.EMPTY) ({ vm.peekFolder(item) }) else null,
                    )
                }
                if (list.isEmpty()) {
                    item(key = "none") {
                        Text("ไม่มีรายการแล้ว", color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp))
                    }
                }
                item(key = "foot") {
                    Text(
                        if (instant) "แคชและโฟลเดอร์ว่างลบถาวร (สร้างใหม่ได้เอง) · รายการที่เหลือเข้าถังขยะ กู้คืนได้ 30 วัน" else "ย้ายเข้าถังขยะ กู้คืนได้ 30 วัน",
                        color = p.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlineButton(
                    if (allOn) "ไม่เลือกทั้งหมด" else "เลือกทั้งหมด",
                    onClick = { vm.setKindSelected(kind, !allOn) },
                    modifier = Modifier.weight(1f).height(50.dp),
                    enabled = list.isNotEmpty(),
                )
                PrimaryButton(
                    when {
                        instant && picked.isEmpty() -> "ล้าง"
                        instant -> "ล้าง (${picked.size})"
                        picked.isEmpty() -> "ย้ายเข้าถังขยะ"
                        else -> "ย้ายเข้าถังขยะ (${picked.size})"
                    },
                    onClick = { confirm = true },
                    modifier = Modifier.weight(1.3f).height(50.dp),
                    enabled = picked.isNotEmpty() && !busy,
                )
            }
        }
    }

    if (confirm) {
        ConfirmCleanDialog(pickedItems(list, sel), st.result?.items ?: emptyList(), onDismiss = { confirm = false }) {
            confirm = false
            vm.moveCleanToTrash(kind)
        }
    }

    val pk = peek
    if (pk != null) {
        val item = list.firstOrNull { it.id == pk.itemId }
        AlertDialog(
            onDismissRequest = { vm.closePeek() },
            confirmButton = { TextButton(onClick = { vm.closePeek() }) { Text("ปิด") } },
            title = { Text(item?.name ?: "ข้างในโฟลเดอร์", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    when {
                        pk.loading -> Text("กำลังอ่าน...")
                        pk.files.isEmpty() -> Text("ไม่มีไฟล์ข้างใน")
                        else -> {
                            Text("ไฟล์ใหญ่สุด ${pk.files.size} ไฟล์", fontSize = 12.sp)
                            Spacer(Modifier.height(6.dp))
                            for ((name, size) in pk.files) {
                                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                    Text(name, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Text(formatBytes(size), fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun CleanRow(item: CleanItem, selected: Boolean, onToggle: () -> Unit, onPeek: (() -> Unit)?) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    val icon: ImageVector = when {
        item.isDir -> Icons.Rounded.Folder
        item.kind == CleanKind.APK -> Icons.Rounded.Android
        item.kind == CleanKind.TEMP -> Icons.Rounded.HourglassBottom
        else -> Icons.Rounded.InsertDriveFile
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, if (selected) p.accent else p.cardBorder), shape)
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TickBox(if (selected) 2 else 0)
        Icon(icon, contentDescription = null, tint = p.accent, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.info,
                color = if (item.kind.warn()) warnColor() else p.muted,
                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (item.relativePath.isNotEmpty() && item.kind != CleanKind.EMPTY) {
                Text(item.relativePath, color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item.sizeBytes > 0L) Text(formatBytes(item.sizeBytes), color = p.text, fontSize = 12.sp)
        if (onPeek != null) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onPeek),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = "ดูข้างใน", tint = p.accent2, modifier = Modifier.size(22.dp))
            }
        }
    }
}

// =========================================================================================
// done
// =========================================================================================

@Composable
fun CleanDoneScreen(vm: MainViewModel, onTab: (String) -> Unit, onHome: () -> Unit, onApps: () -> Unit) {
    val p = LocalPalette.current
    val done by vm.cleanDone.collectAsStateWithLifecycle()
    val last by vm.lastBatch.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    val d = done
    var confirmPurge by remember { mutableStateOf(false) }
    TabScaffold(currentRoute = "home", onTab = onTab) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("ล้างเสร็จแล้ว", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (d == null) {
                PrimaryButton("กลับหน้าหลัก", onClick = onHome, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ScoreRing(d.scoreBefore, "ก่อน", 92.dp, dim = true)
                Text("→", color = p.accent, fontSize = 24.sp)
                ScoreRing(d.scoreAfter, "คะแนนตอนนี้", 146.dp)
            }
            Text(
                if (d.deletedBytes > 0L) "ได้พื้นที่คืนแล้ว ${formatBytes(d.deletedBytes)}" else if (d.trashedBytes > 0L) "ย้ายเข้าถังขยะแล้ว" else "ล้างแล้ว",
                color = p.accent, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Text(
                "พื้นที่ว่าง ${formatBytes(d.spaceBefore.freeBytes)} → ${formatBytes(d.spaceAfter.freeBytes)}",
                color = p.muted, fontSize = 13.sp,
            )
            GlassCard(Modifier.fillMaxWidth(), padding = 14.dp) {
                for ((kind, n, bytes) in d.lines) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text("${kind.title()} $n รายการ", color = p.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(if (bytes > 0) formatBytes(bytes) else "—", color = p.muted, fontSize = 13.sp)
                    }
                }
            }
            if (d.trashedBytes > 0L) {
                GlassCard(Modifier.fillMaxWidth(), padding = 14.dp) {
                    Text("รอคืนอีก ${formatBytes(d.trashedBytes)}", color = p.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "อยู่ในถังขยะ กู้คืนได้ 30 วัน จะได้พื้นที่คืนเมื่อลบถาวร" +
                            if (d.scoreWhenPurged > d.scoreAfter) " และคะแนนจะเป็น ${d.scoreWhenPurged}" else "",
                        color = p.muted, fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlineButton(
                        "ลบถาวรเลย · ได้คืน ${formatBytes(d.trashedBytes)}",
                        onClick = { confirmPurge = true },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        enabled = !busy,
                        danger = true,
                    )
                }
            } else if (d.deletedBytes > 0L) {
                Text("ลบถาวรแล้วทั้งหมด", color = p.muted, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
            val list = apps.apps
            if (list != null) {
                val idle = list.filter { System.currentTimeMillis() - it.lastUsedMs > IDLE_MS }
                if (idle.isNotEmpty()) {
                    NavRow(Icons.Rounded.Apps, "ได้พื้นที่เพิ่มอีก", "แอปไม่ได้ใช้นาน ${idle.size} แอป · ${formatBytes(idle.sumOf { it.totalBytes })}", onApps)
                }
            } else {
                NavRow(Icons.Rounded.Apps, "ได้พื้นที่เพิ่มอีก", "ดูแอปที่กินพื้นที่และไม่ได้ใช้นาน", onApps)
            }
            PrimaryButton("กลับหน้าหลัก", onClick = onHome, modifier = Modifier.fillMaxWidth().height(52.dp))
            val b = last
            if (b != null && b.canUndo && d.batchId != 0L && b.batchId == d.batchId) {
                OutlineButton("เลิกทำ (กู้คืนส่วนที่อยู่ในถังขยะ)", onClick = { vm.undoLast() }, modifier = Modifier.fillMaxWidth().height(48.dp), enabled = !busy)
            } else if (b != null && b.undone) {
                Text("กู้คืนแล้ว", color = p.muted, fontSize = 13.sp)
            }
        }
    }
    if (confirmPurge && d != null) {
        AlertDialog(
            onDismissRequest = { confirmPurge = false },
            title = { Text("ลบถาวร ${formatBytes(d.trashedBytes)}?") },
            text = { Text("ของในถังขยะจากการล้างครั้งนี้จะถูกลบทันที กู้คืนไม่ได้อีก") },
            confirmButton = {
                TextButton(onClick = {
                    confirmPurge = false
                    vm.purgeCleanBatch()
                }) { Text("ลบถาวร", color = p.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmPurge = false }) { Text("ยกเลิก") } },
        )
    }
}
