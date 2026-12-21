package com.example.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun ExportDialog(
    status: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export Project") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (status.contains("Exporting")) {
                    CircularProgressIndicator()
                }
                Text(text = status, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            if (!status.contains("Exporting")) {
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
