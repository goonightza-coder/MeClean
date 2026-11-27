package com.meclean.app.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meclean.app.data.formatBytes
import com.meclean.app.model.Category
import com.meclean.app.ui.Badge
import com.meclean.app.ui.BoxScopePlay
import com.meclean.app.ui.ExtTile
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.Thumb
import com.meclean.app.ui.theme.LocalPalette
import kotlin.math.roundToInt

@Composable
fun TrashScreen(vm: MainViewModel, onTab: (String) -> Unit) {
    val items by vm.trashItems.collectAsStateWithLifecycle()
    val sel by vm.trashSelected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.refreshTrash() }

    TabScaffold(currentRoute = "trash", onTab = onTab) {
        val p = LocalPalette.current
        val now = System.currentTimeMillis()
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("ถังขยะ", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("${items.size} รายการ · ${formatBytes(items.sumOf { it.sizeBytes })}", color = p.muted, fontSize = 13.sp)
                }
                OutlineButton(
                    if (items.isNotEmpty() && sel.size == items.size) "ยกเลิกเลือก" else "เลือกทั้งหมด",
                    onClick = { vm.selectAllTrash() },
                    enabled = items.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 44.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            GlassCard(Modifier.fillMaxWidth(), corner = 18.dp, padding = 12.dp) {
                Text(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        "ใช้ถังขยะของระบบ Android รวมรายการที่ลบจากแอปอื่นด้วย ระบบลบถาวรเองเมื่อครบกำหนด (ประมาณ 30 วัน) พื้นที่จะว่างจริงหลังลบถาวร"
                    } else {
                        "รายการในถังขยะจะถูกลบถาวรอัตโนมัติเมื่อครบ 30 วัน พื้นที่เก็บข้อมูลจะว่างจริงหลังลบถาวร"
                    },
                    color = p.muted, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            if (items.isEmpty()) {
                Text("ถังขยะว่างเปล่า", color = p.muted, fontSize = 15.sp, modifier = Modifier.padding(vertical = 24.dp))
                Spacer(Modifier.weight(1f))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items, key = { it.id }) { t ->
                        val isSel = t.id in sel
                        val shape = RoundedCornerShape(14.dp)
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(shape)
                                .border(BorderStroke(if (isSel) 3.dp else 1.dp, if (isSel) p.accent else p.cardBorder), shape)
                                .clickable(role = Role.Checkbox) { vm.toggleTrashSelect(t.id) },
                        ) {
                            if (t.category == Category.FILE) {
                                Box(Modifier.fillMaxSize().background(p.track), contentAlignment = Alignment.Center) {
                                    ExtTile(t.displayName, Modifier.size(48.dp), corner = 12.dp, fontSize = 13)
                                }
                            } else {
                                Thumb(t.thumbModel, Modifier.fillMaxSize(), sizePx = 300)
                                if (t.category == Category.VIDEO) {
                                    BoxScopePlay(Modifier.align(Alignment.Center), size = 32.dp)
                                }
                            }
                            Badge(
                                "เหลือ ${t.daysLeft(now)} วัน",
                                Color(0xEBFFFFFF), Color(0xFF0A5C3A),
                                Modifier.align(Alignment.BottomStart).padding(6.dp),
                            )
                            if (isSel) {
                                Badge("เลือก", p.accent, Color.White, Modifier.align(Alignment.TopEnd).padding(6.dp))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlineButton("ลบถาวร (${sel.size})", onClick = { confirm = true }, modifier = Modifier.weight(1f), enabled = sel.isNotEmpty() && !busy, danger = true)
                PrimaryButton("กู้คืน (${sel.size})", onClick = { vm.restoreSelectedTrash() }, modifier = Modifier.weight(1.3f), enabled = sel.isNotEmpty() && !busy)
            }
        }
        if (confirm) {
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("ลบถาวร ${sel.size} รายการ?") },
                text = { Text("ลบแล้วกู้คืนไม่ได้อีก") },
                confirmButton = {
                    TextButton(onClick = { confirm = false; vm.deleteSelectedTrashForever() }) { Text("ลบถาวร") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("ยกเลิก") } },
            )
        }
    }
}

private fun toggleRule(cur: List<String>, rule: String): List<String> {
    val without = cur - rule
    if (rule in cur) return if (without.isEmpty()) cur else without
    val conflicting = when (rule) {
        "NEWEST" -> "OLDEST"
        "OLDEST" -> "NEWEST"
        else -> null
    }
    return (if (conflicting != null) without - conflicting else without) + rule
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onTab: (String) -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val buckets by vm.buckets.collectAsStateWithLifecycle()
    val aiAvailable by vm.aiAvailable.collectAsStateWithLifecycle()
    var sim by remember(s.similarityPercent) { mutableFloatStateOf(s.similarityPercent.toFloat()) }

    LaunchedEffect(Unit) { vm.refreshBuckets() }

    TabScaffold(currentRoute = "settings", onTab = onTab) {
        val p = LocalPalette.current
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("ตั้งค่า", color = p.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)

            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                    Text("ความคล้ายขั้นต่ำ", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("${sim.roundToInt()}%", color = p.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = sim,
                    onValueChange = { sim = it },
                    onValueChangeFinished = { vm.updateSettings { st -> st.copy(similarityPercent = sim.roundToInt()) } },
                    valueRange = 70f..100f,
                    steps = 29,
                    colors = SliderDefaults.colors(
                        thumbColor = p.accent,
                        activeTrackColor = p.accent,
                        inactiveTrackColor = p.track,
                    ),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("70% (เจอเยอะ)", color = p.muted, fontSize = 12.sp)
                    Text("100% (เป๊ะ)", color = p.muted, fontSize = 12.sp)
                }
            }

            GlassCard(Modifier.fillMaxWidth(), padding = 16.dp) {
                Text("โฟลเดอร์ที่สแกน", color = p.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (buckets.isEmpty()) {
                    Text(
                        "ยังไม่พบโฟลเดอร์ (ต้องอนุญาตเข้าถึงรูปภาพก่อน)",
                        color = p.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                for ((name, count) in buckets) {
                    ToggleRow(
                        label = name,
                        sub = "$count รูป",
                        checked = name !in s.excludedBuckets,
                        onChange = { on ->
                            vm.updateSettings { st ->
                                st.copy(excludedBuckets = if (on) st.excludedBuckets - name else st.excludedBuckets + name)
                            }
                        },
                    )
                }
            }

            GlassCard(Modifier.fillMaxWidth()) {
                Text("กฎเลือกรูปที่เก็บไว้อัตโนมัติ", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleChip("ความละเอียดสูงสุด", "RESOLUTION", s.keepRules) { r -> vm.updateSettings { st -> st.copy(keepRules = toggleRule(st.keepRules, r)) } }
                    RuleChip("ไฟล์ใหม่สุด", "NEWEST", s.keepRules) { r -> vm.updateSettings { st -> st.copy(keepRules = toggleRule(st.keepRules, r)) } }
                    RuleChip("ไฟล์เก่าสุด", "OLDEST", s.keepRules) { r -> vm.updateSettings { st -> st.copy(keepRules = toggleRule(st.keepRules, r)) } }
                    RuleChip("ชัดที่สุด", "SHARPEST", s.keepRules) { r -> vm.updateSettings { st -> st.copy(keepRules = toggleRule(st.keepRules, r)) } }
                }
                Spacer(Modifier.height(6.dp))
                Text("ลำดับที่เลือกคือลำดับความสำคัญ", color = p.muted, fontSize = 12.sp)
            }

            GlassCard(Modifier.fillMaxWidth()) {
                ToggleRow(
                    label = "โหมดละเอียด (AI)",
                    sub = if (aiAvailable) "จับภาพใส่ฟิลเตอร์/ครอป · สแกนช้าลง" else "ไม่พบโมเดลในแอปนี้ จึงใช้ไม่ได้",
                    checked = s.aiEnabled && aiAvailable,
                    enabled = aiAvailable,
                    onChange = { on -> vm.updateSettings { st -> st.copy(aiEnabled = on) } },
                )
                ToggleRow(
                    label = "แจ้งเตือนเมื่อสแกนเสร็จ",
                    sub = "",
                    checked = s.notifyWhenDone,
                    onChange = { on -> vm.updateSettings { st -> st.copy(notifyWhenDone = on) } },
                )
            }
            ReminderSection(vm, s)
            DocumentsSection(vm, s)
            MemorySection(vm)
            Text(
                "MeClean 1.5.1 · ทำงานในเครื่อง ไม่อัปโหลดรูป",
                color = p.muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ToggleRow(label: String, sub: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (sub.isNotEmpty()) Text(sub, color = p.muted, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = p.accent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFB5D6C4),
                uncheckedBorderColor = Color(0xFFB5D6C4),
            ),
        )
    }
}

@Composable
private fun RuleChip(label: String, rule: String, current: List<String>, onToggle: (String) -> Unit) {
    val p = LocalPalette.current
    val on = rule in current
    val shape = RoundedCornerShape(16.dp)
    val order = current.indexOf(rule) + 1
    Text(
        if (on && current.size > 1) "$order. $label" else label,
        color = if (on) Color.White else p.accent,
        fontSize = 13.sp,
        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (on) p.accent else p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(role = Role.Button) { onToggle(rule) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

private val DAY_LABELS = listOf("อา", "จ", "อ", "พ", "พฤ", "ศ", "ส")
private val DAY_NAMES = listOf("อาทิตย์", "จันทร์", "อังคาร", "พุธ", "พฤหัสบดี", "ศุกร์", "เสาร์")

@Composable
private fun SectionTitle(text: String) {
    val p = LocalPalette.current
    Text(text, color = p.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SmallAction(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    OutlineButton(text, onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 44.dp))
}

@Composable
private fun StepButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(44.dp)
            .clip(shape)
            .background(p.card)
            .border(BorderStroke(1.dp, p.cardBorder), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) p.accent else p.muted, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ReminderSection(vm: MainViewModel, s: com.meclean.app.data.UiSettings) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            vm.updateSettings { st -> st.copy(reminderEnabled = true) }
        } else {
            Toast.makeText(ctx, "ยังไม่ได้อนุญาตการแจ้งเตือน เปิดได้ที่ การตั้งค่าระบบ > แอป > MeClean", Toast.LENGTH_LONG).show()
        }
    }
    SectionTitle("แจ้งเตือน")
    GlassCard(Modifier.fillMaxWidth()) {
        ToggleRow(
            label = "เตือนประจำสัปดาห์",
            sub = "ทุกวัน${DAY_NAMES[(s.reminderDay - 1).coerceIn(0, 6)]} ${String.format(Locale.US, "%02d:00", s.reminderHour)} · บอกจำนวนรูป/วิดีโอ/ไฟล์ซ้ำใหม่",
            checked = s.reminderEnabled,
            onChange = { on ->
                if (!on) {
                    vm.updateSettings { st -> st.copy(reminderEnabled = false) }
                } else if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.updateSettings { st -> st.copy(reminderEnabled = true) }
                }
            },
        )
        Spacer(Modifier.height(6.dp))
        Text("วัน", color = p.muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (day in 1..7) {
                val on = s.reminderDay == day
                val shape = RoundedCornerShape(12.dp)
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(shape)
                        .background(if (on) p.accent else p.card)
                        .border(BorderStroke(1.dp, p.cardBorder), shape)
                        .clickable(role = Role.RadioButton) { vm.updateSettings { st -> st.copy(reminderDay = day) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        DAY_LABELS[day - 1],
                        color = if (on) (if (p.dark) Color(0xFF052E1C) else Color.White) else p.accent,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("เวลา", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                StepButton("−") { vm.updateSettings { st -> st.copy(reminderHour = (st.reminderHour + 23) % 24) } }
                Text(String.format(Locale.US, "%02d:00", s.reminderHour), color = p.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                StepButton("+") { vm.updateSettings { st -> st.copy(reminderHour = (st.reminderHour + 1) % 24) } }
            }
        }
    }
}

private val ALL_FILE_TYPES = listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DocumentsSection(vm: MainViewModel, s: com.meclean.app.data.UiSettings) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    var filesOk by remember { mutableStateOf(Permissions.filesGranted(ctx)) }
    OnResume { filesOk = Permissions.filesGranted(ctx) }
    val legacyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        filesOk = Permissions.filesGranted(ctx)
    }
    SectionTitle("ไฟล์เอกสาร")
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("สิทธิ์เข้าถึงไฟล์ทั้งหมด", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (filesOk) "เปิดแล้ว" else "ยังไม่ได้เปิด · จำเป็นสำหรับหมวด \"ไฟล์\"",
                    color = p.muted, fontSize = 12.sp,
                )
            }
            if (!filesOk) {
                SmallAction("เปิดสิทธิ์", onClick = {
                    if (!Permissions.openFilesSettings(ctx)) legacyLauncher.launch(Permissions.required())
                })
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("ชนิดไฟล์", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in ALL_FILE_TYPES) {
                val on = t in s.fileTypes
                val shape = RoundedCornerShape(16.dp)
                Text(
                    t,
                    color = if (on) (if (p.dark) Color(0xFF052E1C) else Color.White) else p.accent,
                    fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(shape)
                        .background(if (on) p.accent else p.card)
                        .border(BorderStroke(1.dp, p.cardBorder), shape)
                        .clickable(role = Role.Checkbox) {
                            vm.updateSettings { st ->
                                val next = if (t in st.fileTypes) st.fileTypes - t else st.fileTypes + t
                                if (next.isEmpty()) st else st.copy(fileTypes = next)
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        ToggleRow(
            label = "ตรวจเวอร์ชันใกล้เคียง",
            sub = "ช้าลงเล็กน้อย · ไม่เลือกอัตโนมัติ",
            checked = s.nearVersions,
            onChange = { on -> vm.updateSettings { st -> st.copy(nearVersions = on) } },
        )
        ToggleRow(
            label = "รวมไฟล์ซ่อน",
            sub = "ไฟล์ซ่อนส่วนใหญ่เป็นแคชของแอป เปิดเมื่อจำเป็นเท่านั้น",
            checked = s.includeHidden,
            onChange = { on -> vm.updateSettings { st -> st.copy(includeHidden = on) } },
        )
    }
}

@Composable
private fun MemorySection(vm: MainViewModel) {
    val p = LocalPalette.current
    val memory by vm.memory.collectAsStateWithLifecycle()
    val keptBlurry by vm.keptBlurry.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshMemory() }
    val last = vm.lastScanMs()
    SectionTitle("ความจำของแอป")
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("กลุ่มที่ยืนยันว่าไม่ใช่ภาพซ้ำ", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("${memory.first} กลุ่ม · จะไม่แสดงอีก", color = p.muted, fontSize = 12.sp)
            }
            SmallAction("ล้าง", onClick = { vm.clearIgnored() }, enabled = memory.first > 0)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("รูปเบลอ/มืดที่เก็บไว้", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("$keptBlurry รูป · ไม่แจ้งว่าเบลอ/มืดอีก", color = p.muted, fontSize = 12.sp)
            }
            SmallAction("ล้าง", onClick = { vm.clearKeptBlurry() }, enabled = keptBlurry > 0)
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("ผลสแกนที่บันทึกไว้", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (last > 0) SimpleDateFormat("d MMM HH:mm", Locale("th", "TH")).format(Date(last)) + " · " + formatBytes(memory.second)
                    else "ยังไม่มี · " + formatBytes(memory.second),
                    color = p.muted, fontSize = 12.sp,
                )
            }
            SmallAction("ล้าง", onClick = { vm.clearSavedResult() }, enabled = memory.second > 0)
        }
    }
}
