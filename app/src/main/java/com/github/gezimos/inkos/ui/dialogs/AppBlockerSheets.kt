package com.github.gezimos.inkos.ui.dialogs

import android.text.format.DateFormat
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.gezimos.inkos.R
import com.github.gezimos.inkos.helper.AppBlockerPolicy
import com.github.gezimos.inkos.style.SettingsTheme
import com.github.gezimos.inkos.style.Theme
import java.util.Locale

@Composable
fun TimeOfDayPickerSheet(
    title: String,
    initialMinuteOfDay: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val is24h = remember(context) { DateFormat.is24HourFormat(context) }
    var hour by remember { mutableIntStateOf((initialMinuteOfDay.coerceIn(0, 1439)) / 60) }
    var minute by remember { mutableIntStateOf((initialMinuteOfDay.coerceIn(0, 1439)) % 60) }

    val formatted = AppBlockerPolicy.formatTimeOfDay(hour * 60 + minute, is24h)

    Column(modifier = Modifier.fillMaxWidth()) {
        SheetTitle(title)
        Text(
            text = formatted,
            style = SettingsTheme.typography.title.copy(fontSize = 28.sp, fontWeight = FontWeight.Bold),
            color = Theme.colors.text,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        )

        TimeStepperRow(
            label = stringResource(R.string.app_blocker_hour),
            valueText = String.format(Locale.US, "%02d", hour),
            onDecrement = { hour = (hour + 23) % 24 },
            onIncrement = { hour = (hour + 1) % 24 },
        )
        TimeStepperRow(
            label = stringResource(R.string.app_blocker_minute),
            valueText = String.format(Locale.US, "%02d", minute),
            onDecrement = {
                val snapped = ((minute - 5) / 5) * 5
                minute = if (minute == 0) 55 else snapped.coerceAtLeast(0)
            },
            onIncrement = {
                minute = if (minute >= 55) 0 else ((minute / 5) + 1) * 5
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = Theme.colors.text, style = SettingsTheme.typography.button)
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = {
                onConfirm(hour * 60 + minute)
                onDismiss()
            }) {
                Text(stringResource(R.string.btn_save), color = Theme.colors.text, style = SettingsTheme.typography.button)
            }
        }
    }
}

@Composable
private fun TimeStepperRow(
    label: String,
    valueText: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = SettingsTheme.typography.item,
            color = Theme.colors.text,
            modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "−",
                style = SettingsTheme.typography.title,
                color = Theme.colors.text,
                modifier = Modifier
                    .clickable { onDecrement() }
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            )
            Text(
                text = valueText,
                style = SettingsTheme.typography.item.copy(fontWeight = FontWeight.Bold),
                color = Theme.colors.text,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(44.dp)
            )
            Text(
                text = "+",
                style = SettingsTheme.typography.title,
                color = Theme.colors.text,
                modifier = Modifier
                    .clickable { onIncrement() }
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun SnoozePledgeSheet(
    snoozeMinutes: Int,
    onSnoozeConfirmed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val target = AppBlockerPolicy.SNOOZE_PLEDGE
    var typed by remember { mutableStateOf("") }
    var pasteWarning by remember { mutableStateOf(false) }

    val normalizedTyped = typed.trimStart().replace(Regex("\\s+"), " ").lowercase(Locale.US)
    val normalizedTarget = target.lowercase(Locale.US)
    val matches = AppBlockerPolicy.matchesPledge(typed)
    val hasPrefixMismatch = normalizedTyped.isNotEmpty() && !normalizedTarget.startsWith(normalizedTyped)

    Column(modifier = Modifier.fillMaxWidth()) {
        SheetTitle(stringResource(R.string.app_blocker_pledge_title))

        Text(
            text = stringResource(R.string.app_blocker_pledge_instruction),
            style = SettingsTheme.typography.item.copy(fontSize = 14.sp),
            color = Theme.colors.text.copy(alpha = 0.8f),
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Text(
            text = target,
            style = SettingsTheme.typography.item.copy(fontSize = 15.sp, lineHeight = 22.sp),
            color = Theme.colors.text,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Theme.colors.text, RoundedCornerShape(8.dp))
                .padding(12.dp)
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = typed,
            onValueChange = { proposed ->
                val cleaned = proposed.replace("\n", " ")
                if (AppBlockerPolicy.isLikelyPaste(typed, cleaned)) {
                    pasteWarning = true
                } else {
                    pasteWarning = false
                    typed = cleaned
                }
            },
            placeholder = {
                Text(
                    text = stringResource(R.string.app_blocker_pledge_hint),
                    color = Theme.colors.text.copy(alpha = 0.45f)
                )
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 5,
            textStyle = SettingsTheme.typography.item.copy(color = Theme.colors.text, fontSize = 15.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Theme.colors.text,
                unfocusedBorderColor = Theme.colors.text.copy(alpha = 0.5f),
                cursorColor = Theme.colors.text,
            ),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
        )

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val feedback = when {
                pasteWarning -> stringResource(R.string.app_blocker_pledge_no_paste)
                hasPrefixMismatch -> stringResource(R.string.app_blocker_pledge_mismatch)
                else -> ""
            }
            Text(
                text = feedback,
                style = SettingsTheme.typography.item.copy(fontSize = 12.sp),
                color = Theme.colors.text.copy(alpha = 0.85f),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${typed.length} / ${target.length}",
                style = SettingsTheme.typography.item.copy(fontSize = 12.sp),
                color = Theme.colors.text.copy(alpha = 0.7f)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = Theme.colors.text,
                    style = SettingsTheme.typography.button
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = matches,
                onClick = {
                    if (matches) {
                        onSnoozeConfirmed()
                        onDismiss()
                    }
                }
            ) {
                Text(
                    text = stringResource(R.string.app_blocker_pledge_confirm_fmt, snoozeMinutes),
                    color = if (matches) Theme.colors.text else Theme.colors.text.copy(alpha = 0.3f),
                    style = SettingsTheme.typography.button
                )
            }
        }
    }
}
