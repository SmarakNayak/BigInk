package com.github.gezimos.inkos.ui.dialogs

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.gezimos.inkos.R
import com.github.gezimos.inkos.data.Prefs
import com.github.gezimos.inkos.helper.AiFolderCatalog
import com.github.gezimos.inkos.helper.utils.VibrationHelper
import com.github.gezimos.inkos.style.SettingsTheme
import com.github.gezimos.inkos.style.Theme
import com.github.gezimos.inkos.ui.compose.InkSearchField
import java.text.Collator
import java.util.Locale

fun loadInstalledLaunchableApps(context: Context): Map<String, String> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = pm.queryIntentActivities(intent, 0)
    val selfPkg = context.packageName
    val map = LinkedHashMap<String, String>()
    for (ri in resolved) {
        val pkg = ri.activityInfo?.packageName ?: continue
        if (pkg == selfPkg || pkg in map) continue
        val label = ri.loadLabel(pm)?.toString()?.trim().takeIf { !it.isNullOrBlank() } ?: pkg
        map[pkg] = label
    }
    return map
}

fun launchPackageFromDock(context: Context, packageName: String): Boolean {
    val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

/**
 * High-contrast e-ink folder sheet opened by the Robot icon on the Home Dock.
 * Lists installed AI apps (ChatGPT, Gemini, Claude by default) with an inline Edit mode
 * to pin/unpin any installed app.
 */
@Composable
fun AiFolderSheet(
    prefs: Prefs,
    startInEditMode: Boolean = false,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val textColor = Theme.colors.text
    val bgColor = Theme.colors.background

    val installedApps = remember { loadInstalledLaunchableApps(context) }
    var customPackages by remember { mutableStateOf(prefs.dockAiFolderApps) }
    var editing by remember { mutableStateOf(startInEditMode) }

    val entries = remember(installedApps, customPackages) {
        AiFolderCatalog.resolveEntries(installedApps, customPackages)
    }

    if (editing) {
        AiFolderEditorContent(
            installedApps = installedApps,
            initialSelected = AiFolderCatalog.initialSelectionForEditor(installedApps.keys, customPackages),
            onSave = { selected ->
                // If user clears everything, revert to auto-curated defaults.
                prefs.dockAiFolderApps = selected
                customPackages = selected
                if (startInEditMode) {
                    onDismiss()
                } else {
                    editing = false
                }
            },
            onCancel = {
                if (startInEditMode) onDismiss() else editing = false
            }
        )
        return
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.SmartToy,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.dock_ai_folder_title),
                    style = SettingsTheme.typography.title,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                )
            }
            Text(
                text = stringResource(R.string.dock_ai_folder_edit),
                style = SettingsTheme.typography.body,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor,
                modifier = Modifier
                    .border(1.5.dp, textColor, RoundedCornerShape(6.dp))
                    .clickable {
                        VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
                        editing = true
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        if (entries.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.dock_ai_folder_empty),
                    style = SettingsTheme.typography.body,
                    fontSize = 15.sp,
                    color = textColor.copy(alpha = 0.75f),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .background(textColor, RoundedCornerShape(8.dp))
                        .clickable {
                            VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
                            editing = true
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dock_ai_folder_add_apps),
                        style = SettingsTheme.typography.body,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = bgColor
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                entries.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, textColor, RoundedCornerShape(10.dp))
                            .clickable {
                                VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
                                onDismiss()
                                launchPackageFromDock(context, item.packageName)
                            }
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = item.label,
                            style = SettingsTheme.typography.body,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = textColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
    }
}

@Composable
private fun AiFolderEditorContent(
    installedApps: Map<String, String>,
    initialSelected: Set<String>,
    onSave: (Set<String>) -> Unit,
    onCancel: () -> Unit,
) {
    val textColor = Theme.colors.text
    val bgColor = Theme.colors.background

    var selected by remember { mutableStateOf(initialSelected) }
    var query by remember { mutableStateOf("") }

    val sortedAll = remember(installedApps) {
        val collator = Collator.getInstance(Locale.getDefault())
        installedApps.entries
            .map { AiFolderCatalog.AiAppItem(it.key, it.value) }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    val filtered = remember(sortedAll, query, selected) {
        val q = query.trim()
        sortedAll.filter { entry ->
            q.isEmpty() ||
                entry.label.contains(q, ignoreCase = true) ||
                entry.packageName.contains(q, ignoreCase = true)
        }.sortedByDescending { it.packageName in selected }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SheetTitle(stringResource(R.string.dock_ai_folder_edit_title))

        InkSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.search),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 6.dp)
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(filtered, key = { it.packageName }) { item ->
                val isChecked = item.packageName in selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = if (isChecked) 2.dp else 1.dp,
                            color = if (isChecked) textColor else textColor.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable {
                            VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
                            selected = if (isChecked) selected - item.packageName else selected + item.packageName
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .background(
                                color = if (isChecked) textColor else bgColor,
                                shape = RoundedCornerShape(4.dp)
                            )
                            .border(1.5.dp, textColor, RoundedCornerShape(4.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isChecked) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = bgColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = item.label,
                        style = SettingsTheme.typography.body,
                        fontSize = 15.sp,
                        fontWeight = if (isChecked) FontWeight.Bold else FontWeight.Normal,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onCancel) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = textColor,
                    style = SettingsTheme.typography.body
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .background(textColor, RoundedCornerShape(8.dp))
                    .clickable {
                        VibrationHelper.trigger(VibrationHelper.Effect.CLICK)
                        onSave(selected)
                    }
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.btn_save),
                    color = bgColor,
                    fontWeight = FontWeight.Bold,
                    style = SettingsTheme.typography.body
                )
            }
        }
    }
}
