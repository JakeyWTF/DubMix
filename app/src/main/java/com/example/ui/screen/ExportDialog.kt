package com.example.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.util.Strings

@Composable
fun ExportDialog(
    status: String,
    currentLang: String = "ru",
    onDismiss: () -> Unit
) {
    val isInProgress = status.contains("Exporting") ||
        status.contains("Сведение") ||
        status.contains("Mixing") ||
        status.contains("saving") ||
        status.contains("сохранение")
    val pctMatch = Regex("\\((\\d+)%\\)").find(status)
    val progress = pctMatch?.groupValues?.get(1)?.toFloatOrNull()?.div(100f)

    AlertDialog(
        onDismissRequest = { if (!isInProgress) onDismiss() },
        title = { Text(Strings.get("export_project", currentLang)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (isInProgress) {
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        CircularProgressIndicator()
                    }
                }
                Text(text = status, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            if (!isInProgress) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_export_dialog")
                ) {
                    Text("OK")
                }
            }
        }
    )
}
