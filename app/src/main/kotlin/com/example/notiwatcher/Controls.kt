package com.example.notiwatcher

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ConfirmAction(
  title: String,
  description: String,
  action: String,
  onDismiss: () -> Unit,
  onConfirm: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(description) },
    confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
  )
}

@Composable
internal fun SwitchSetting(
  label: String,
  description: String,
  checked: Boolean,
  enabled: Boolean = true,
  onToggle: (Boolean) -> Unit,
) {
  Row(
    Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, onValueChange = onToggle).padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
      Text(label, style = MaterialTheme.typography.titleSmall)
      Hint(description)
    }
    Switch(checked, onCheckedChange = null, enabled = enabled)
  }
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
  Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun timeLabel(millis: Long): String {
  val context = LocalContext.current
  val date = Date(millis)
  val skeleton = if (android.text.format.DateFormat.is24HourFormat(context)) "Hms" else "hms"
  val pattern = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton)
  val time = android.text.format.DateFormat.format(pattern, date).toString()
  return if (android.text.format.DateUtils.isToday(millis)) time
  else "${DateFormat.getDateInstance(DateFormat.SHORT).format(date)} $time"
}
