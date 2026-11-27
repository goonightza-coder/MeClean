package com.meclean.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meclean.app.ui.theme.MeCleanTheme

/** Shown once after the app closed by itself: the text can be copied and sent to the developer. */
@Composable
fun CrashReportDialog(report: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    MeCleanTheme(dark = isSystemInDarkTheme()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("แอปปิดไปเองเมื่อครั้งก่อน") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text("กด \"คัดลอก\" แล้ววางส่งให้ผู้พัฒนา เพื่อหาสาเหตุ ข้อความนี้มีแค่ข้อมูลข้อผิดพลาดและรุ่นเครื่อง", fontSize = 13.sp)
                    Text(report, fontSize = 10.sp, fontFamily = FontFamily.Monospace, lineHeight = 13.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("MeClean crash", report))
                        Toast.makeText(ctx, "คัดลอกแล้ว", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        // ignore
                    }
                    onDismiss()
                }) { Text("คัดลอก") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("ปิด") } },
        )
    }
}
