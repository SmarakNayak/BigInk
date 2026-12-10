package com.github.gezimos.inkos.ui.dialogs

import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.gezimos.common.showShortToast
import com.github.gezimos.inkos.R
import com.github.gezimos.inkos.helper.AppBlockerPolicy
import com.github.gezimos.inkos.helper.IconUtility
import com.github.gezimos.inkos.helper.utils.VibrationHelper
import com.github.gezimos.inkos.style.SettingsTheme
import com.github.gezimos.inkos.style.Theme
import com.github.gezimos.inkos.ui.compose.InkSearchField
import java.util.Locale

data class BanlistAppEntry(
    val label: String,
    val packageName: String,
)

@Composable
fun BanlistAppsSheet(
    apps: List<BanlistAppEntry>,
    initialSelected: Set<String>,
    allowRemoval: Boolean,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val textColor = Theme.colors.text
    val bgColor = Theme.colors.background

    var selected by remember { mutableStateOf(initialSelected) }
    var query by remember { mutableStateOf("") }
    var showSelectedOnly by remember { mutableStateOf(false) }

    val filteredApps = remember(apps, selected, query, showSelectedOnly) {
        val q = query.trim()
        apps.filter { entry ->
            (!showSelectedOnly || entry.packageName in selected) &&
                (q.isEmpty() || entry.label.contains(q, ignoreCase = true) || entry.packageName.contains(q, ignoreCase = true))
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SheetTitle(stringResource(R.string.app_blocker_banlist_title_fmt, selected.size))

        InkSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.search_apps_hint),
            fontSize = 15.sp
        )

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterPill(
                label = stringResource(R.string.app_blocker_filter_all_fmt, apps.size),
                active = !showSelectedOnly,
                textColor = textColor,
                bgColor = bgColor,
                onClick = { showSelectedOnly = false }
            )
            FilterPill(
                label = stringResource(R.string.app_blocker_filter_selected_fmt, selected.size),
                active = showSelectedOnly,
                textColor = textColor,
                bgColor = bgColor,
                onClick = { showSelectedOnly = true }
            )
        }

        Spacer(Modifier.height(10.dp))

        if (filteredApps.isEmpty()) {
            Text(
                text = stringResource(R.string.no_matching_items),
                style = SettingsTheme.typography.item,
                color = textColor.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                textAlign = TextAlign.Center
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filteredApps, key = { it.packageName }) { entry ->
                    val isChecked = entry.packageName in selected
                    val isLockedEntry = !allowRemoval && entry.packageName in initialSelected
                    BanlistAppRow(
                        entry = entry,
                        checked = isChecked,
                        locked = isLockedEntry,
                        textColor = textColor,
                        bgColor = bgColor,
                        onToggle = {
                            if (isChecked && isLockedEntry) {
                                context.showShortToast(context.getString(R.string.app_blocker_add_only_toast))
                            } else {
                                try { VibrationHelper.trigger(VibrationHelper.Effect.CLICK) } catch (_: Exception) {}
                                selected = if (isChecked) {
                                    selected - entry.packageName
                                } else {
                                    selected + entry.packageName
                                }
                            }
                        }
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = textColor, style = SettingsTheme.typography.button)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .background(textColor, RoundedCornerShape(8.dp))
                    .clickable {
                        onConfirm(selected)
                        onDismiss()
                    }
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.btn_save),
                    color = bgColor,
                    style = SettingsTheme.typography.button.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    textColor: Color,
    bgColor: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .border(1.5.dp, textColor, shape)
            .background(if (active) textColor else Color.Transparent, shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (active) bgColor else textColor,
            style = SettingsTheme.typography.item.copy(
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
            )
        )
    }
}

@Composable
private fun BanlistAppRow(
    entry: BanlistAppEntry,
    checked: Boolean,
    locked: Boolean,
    textColor: Color,
    bgColor: Color,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val appIcon = remember(entry.packageName) {
        try {
            val drawable = context.packageManager.getApplicationIcon(entry.packageName)
            IconUtility.drawableToBitmap(drawable, 96).asImageBitmap()
        } catch (_: Exception) {
            null
        }
    }

    val rowShape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (checked) Modifier.border(2.dp, textColor, rowShape)
                else Modifier.border(1.dp, textColor.copy(alpha = 0.25f), rowShape)
            )
            .clickable { onToggle() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // High-contrast square checkbox (solid filled + inverted checkmark when selected)
        val boxShape = RoundedCornerShape(5.dp)
        Box(
            modifier = Modifier
                .size(24.dp)
                .border(2.dp, textColor, boxShape)
                .background(if (checked) textColor else Color.Transparent, boxShape),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = bgColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        if (appIcon != null) {
            Image(
                painter = BitmapPainter(appIcon),
                contentDescription = null,
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(10.dp))
        }

        Text(
            text = entry.label,
            style = SettingsTheme.typography.item.copy(
                fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal
            ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (checked) {
            Spacer(Modifier.width(8.dp))
            if (locked) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .background(textColor, RoundedCornerShape(4.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_blocker_banned_tag),
                    color = bgColor,
                    style = SettingsTheme.typography.item.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        }
    }
}

private val QUICK_ADD_WEBSITES = listOf(
    "youtube.com",
    "reddit.com",
    "x.com",
    "instagram.com",
    "tiktok.com",
    "facebook.com",
    "twitch.tv",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BanlistWebsitesSheet(
    initialWebsites: Set<String>,
    allowRemoval: Boolean,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val textColor = Theme.colors.text
    val bgColor = Theme.colors.background

    var websites by remember { mutableStateOf(initialWebsites) }
    var input by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun addDomainFromInput() {
        val normalized = AppBlockerPolicy.normalizeDomain(input)
        if (normalized == null) {
            errorMsg = context.getString(R.string.app_blocker_website_invalid)
            return
        }
        errorMsg = null
        websites = websites + normalized
        input = ""
        try { VibrationHelper.trigger(VibrationHelper.Effect.CLICK) } catch (_: Exception) {}
    }

    val sortedSites = remember(websites) { websites.sorted() }
    val suggestions = remember(websites) { QUICK_ADD_WEBSITES.filter { it !in websites } }

    Column(modifier = Modifier.fillMaxWidth()) {
        SheetTitle(stringResource(R.string.app_blocker_websites_title_fmt, websites.size))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = {
                    input = it.replace("\n", "")
                    if (errorMsg != null) errorMsg = null
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.app_blocker_website_hint),
                        color = textColor.copy(alpha = 0.45f)
                    )
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
                textStyle = SettingsTheme.typography.item.copy(color = textColor, fontSize = 15.sp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = textColor,
                    unfocusedBorderColor = textColor.copy(alpha = 0.5f),
                    cursorColor = textColor,
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { addDomainFromInput() })
            )
            Box(
                modifier = Modifier
                    .background(textColor, RoundedCornerShape(8.dp))
                    .clickable { addDomainFromInput() }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_blocker_website_add),
                    color = bgColor,
                    style = SettingsTheme.typography.button.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        if (errorMsg != null) {
            Text(
                text = errorMsg!!,
                style = SettingsTheme.typography.item.copy(fontSize = 12.sp),
                color = textColor.copy(alpha = 0.85f),
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (suggestions.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.app_blocker_website_quick_add),
                style = SettingsTheme.typography.item.copy(fontSize = 12.sp),
                color = textColor.copy(alpha = 0.7f),
                modifier = Modifier.padding(bottom = 6.dp)
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                suggestions.forEach { domain ->
                    Box(
                        modifier = Modifier
                            .border(1.5.dp, textColor, RoundedCornerShape(6.dp))
                            .clickable {
                                websites = websites + domain
                                try { VibrationHelper.trigger(VibrationHelper.Effect.CLICK) } catch (_: Exception) {}
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "+ $domain",
                            color = textColor,
                            style = SettingsTheme.typography.item.copy(fontSize = 13.sp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (sortedSites.isEmpty()) {
            Text(
                text = stringResource(R.string.app_blocker_website_empty),
                style = SettingsTheme.typography.item.copy(fontSize = 14.sp),
                color = textColor.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(sortedSites, key = { it }) { domain ->
                    val isLockedEntry = !allowRemoval && domain in initialWebsites
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, textColor, RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = domain,
                            style = SettingsTheme.typography.item.copy(fontWeight = FontWeight.Bold),
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (isLockedEntry) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable {
                                        context.showShortToast(context.getString(R.string.app_blocker_website_remove_locked))
                                    }
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clickable {
                                        websites = websites - domain
                                        try { VibrationHelper.trigger(VibrationHelper.Effect.CLICK) } catch (_: Exception) {}
                                    }
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel), color = textColor, style = SettingsTheme.typography.button)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .background(textColor, RoundedCornerShape(8.dp))
                    .clickable {
                        onConfirm(websites)
                        onDismiss()
                    }
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.btn_save),
                    color = bgColor,
                    style = SettingsTheme.typography.button.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}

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
