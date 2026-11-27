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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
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
import com.meclean.app.data.formatBytes
import com.meclean.app.ui.GlassCard
import com.meclean.app.ui.MainViewModel
import com.meclean.app.ui.NoteBox
import com.meclean.app.ui.OnResume
import com.meclean.app.ui.OutlineButton
import com.meclean.app.ui.Permissions
import com.meclean.app.ui.PrimaryButton
import com.meclean.app.ui.TabScaffold
import com.meclean.app.ui.theme.LocalPalette

private fun CleanKind.title(): String = when (this) {
    CleanKind.ORPHAN -> "ไฟล์กำพร้า"
    CleanKind.APK -> "ไฟล์ติดตั้ง (.apk)"
    CleanKind.TEMP -> "ไฟล์ชั่วคราว"
    CleanKind.LARGE -> "ไฟล์ใหญ่ (50 อันดับ)"
    CleanKind.UNKNOWN -> "ไม่รู้ว่าเป็นของแอปไหน"
    CleanKind.EMPTY -> "โฟลเดอร์ว่าง"
    CleanKind.OLD -> "ดาวน์โหลดเก่าและไฟล์สำรอง"
}

private fun CleanKind.note(): String = when (this) {
    CleanKind.ORPHAN -> "ไม่เลือกให้ · โฟลเดอร์ของแอปที่ไม่พบในเครื่องแล้ว อาจยังมีข้อมูลที่คุณต้องการ ตรวจก่อนลบ"
    CleanKind.APK -> "เลือกให้เฉพาะไฟล์ของแอปที่ติดตั้งรุ่นเดียวกันหรือใหม่กว่าแล้ว"
    CleanKind.TEMP -> "เลือกให้ · ตัวอย่างภาพ ไฟล์ชั่วคราว ไฟล์บันทึกเก่า และดาวน์โหลดไม่ครบ"
    CleanKind.LARGE -> "ไม่เลือกให้ · ดูแล้วเลือกเอง"
    CleanKind.UNKNOWN -> "ไม่เลือกให้ · ตรวจก่อนลบ"
    CleanKind.EMPTY -> "เลือกให้"
    CleanKind.OLD -> "ไม่เลือกให้"
}

private val ORDER = CleanKind.values().toList()

@Composable
fun CleanScreen(
    vm: MainViewModel,
    onTab: (String) -> Unit,
    onBack: () -> Unit,
    onRequestPermission: () -> Unit,
) {
    val ctx = LocalContext.current
    val p = LocalPalette.current
    val st by vm.clean.collectAsStateWithLifecycle()
    val sel by vm.cleanSelected.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(Permissions.filesGranted(ctx)) }
    OnResume { granted = Permissions.filesGranted(ctx) }

    // first visit with permission: start scanning right away
    LaunchedEffect(granted) {
        if (granted && st.result == null && !st.running && st.error == null) vm.startCleanScan()
    }

    val result = st.result
    val items = result?.items ?: emptyList()
    // a ticked folder already contains ticked items inside it: count each byte once
    val tickedDirs = items.filter { it.id in sel && it.isDir }.map { it.path.trimEnd('/') + "/" }
    val selectedItems = items.filter { it.id in sel && tickedDirs.none { d -> it.path.startsWith(d) } }
    val selectedBytes = selectedItems.sumOf { it.sizeBytes }
    val recommendedBytes = items.filter { it.recommended }.sumOf { it.sizeBytes }

    TabScaffold(currentRoute = "home", onTab = onTab) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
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
                Column(Modifier.weight(1f)) {
                    Text("ทำความสะอาด", color = p.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            !granted -> "ต้องเปิดสิทธิ์เข้าถึงไฟล์ทั้งหมด"
                            st.running -> "กำลังสแกน..."
                            result != null -> "สแกนเสร็จ · ที่แนะนำ ${formatBytes(recommendedBytes)}"
                            else -> "ไฟล์กำพร้า · ไฟล์ติดตั้ง · ไฟล์ชั่วคราว · ไฟล์ใหญ่"
                        },
                        color = p.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            when {
                !granted -> Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text("ต้องเปิดสิทธิ์ \"เข้าถึงไฟล์ทั้งหมด\"", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "ใช้หาไฟล์กำพร้า ไฟล์ติดตั้ง ไฟล์ชั่วคราว และไฟล์ใหญ่ในที่เก็บข้อมูลของเครื่อง แอปไม่ส่งข้อมูลออกนอกเครื่อง",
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
                        if (st.total > 0) {
                            LinearProgressIndicator(
                                progress = { (st.done.toFloat() / st.total).coerceIn(0f, 1f) },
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

                else -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        for (kind in ORDER) {
                            val list = items.filter { it.kind == kind }
                            if (list.isEmpty()) continue
                            item(key = "h_" + kind.name) {
                                SectionHeader(kind, list)
                            }
                            items(list, key = { it.id }) { item ->
                                CleanRow(item, selected = item.id in sel) { vm.toggleClean(item.id) }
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
                                            formatBytes(result.appCacheBytes) + " · แคชของแอปอื่นล้างไม่ได้ (ข้อจำกัดของ Android)",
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
                        item(key = "limits") {
                            Text(
                                "สแกนข้อมูลใน Android/data และ Android/obb ไม่ได้ เพราะ Android ไม่อนุญาต · ทุกอย่างเข้าถังขยะ กู้คืนได้ 30 วัน",
                                color = p.muted, fontSize = 11.sp, textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlineButton("เลือกที่แนะนำ", onClick = { vm.selectRecommendedClean() }, modifier = Modifier.weight(1f).height(50.dp))
                        PrimaryButton(
                            if (selectedItems.isEmpty()) "ย้ายเข้าถังขยะ" else "ย้ายเข้าถังขยะ (${selectedItems.size}) · ${formatBytes(selectedBytes)}",
                            onClick = { vm.moveCleanToTrash() },
                            modifier = Modifier.weight(1.4f).height(50.dp),
                            enabled = selectedItems.isNotEmpty() && !busy,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(kind: CleanKind, list: List<CleanItem>) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(kind.title(), color = p.text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(formatBytes(list.sumOf { it.sizeBytes }), color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        val warn = kind == CleanKind.ORPHAN
        Text(
            kind.note(),
            color = if (warn) (if (p.dark) Color(0xFFFCD34D) else Color(0xFF854D0E)) else p.muted,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun CleanRow(item: CleanItem, selected: Boolean, onToggle: () -> Unit) {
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
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val boxShape = RoundedCornerShape(7.dp)
        Box(
            Modifier
                .size(24.dp)
                .clip(boxShape)
                .background(if (selected) p.accent else Color.Transparent)
                .border(BorderStroke(1.5.dp, if (selected) p.accent else p.muted), boxShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = if (p.dark) Color(0xFF052E1C) else Color.White, modifier = Modifier.size(16.dp))
        }
        Icon(icon, contentDescription = null, tint = p.accent, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.info,
                color = if (item.kind == CleanKind.ORPHAN) (if (p.dark) Color(0xFFFCD34D) else Color(0xFF854D0E)) else p.muted,
                fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (item.relativePath.isNotEmpty()) {
                Text(item.relativePath, color = p.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(formatBytes(item.sizeBytes), color = p.text, fontSize = 12.sp, maxLines = 1)
    }
}
