// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf.ui.components

import android.app.LocaleManager
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.os.LocaleListCompat
import com.max97k.pddf.R
import com.max97k.pddf.data.DensityMode
import com.max97k.pddf.data.NotificationPreference
import com.max97k.pddf.data.ThemeMode

@Composable
private fun SettingsSectionHeader(
    title: String,
    subtitle: String? = null
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
    )
    if (subtitle != null) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun <T> SegmentedSettingSection(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    subtitle: String? = null
) {
    SettingsSectionHeader(title = title, subtitle = subtitle)
    Spacer(modifier = Modifier.height(6.dp))
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
    ) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = selected == option,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                label = {
                    Text(
                        text = label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsBottomSheet(
    currentTheme: ThemeMode,
    currentDensity: DensityMode,
    currentBatchNotificationPreference: NotificationPreference,
    screenshotProtectionEnabled: Boolean,
    currentAutoLockDuration: Long,
    onThemeSelected: (ThemeMode) -> Unit,
    onDensitySelected: (DensityMode) -> Unit,
    onBatchNotificationSelected: (NotificationPreference) -> Unit,
    onScreenshotProtectionToggled: (Boolean) -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit,
    onAutoLockDurationSelected: (Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState()
    val scrollState = rememberScrollState()
    val transparentListColors = ListItemDefaults.colors(containerColor = Color.Transparent)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(
            securePolicy = if (screenshotProtectionEnabled) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        ),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = stringResource(R.string.title_settings),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            HorizontalDivider()
            Spacer(modifier = Modifier.height(12.dp))

            SettingsSectionHeader(title = stringResource(R.string.settings_section_appearance))
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    ThemeMode.SYSTEM to stringResource(R.string.theme_system_default),
                    ThemeMode.LIGHT to stringResource(R.string.theme_light),
                    ThemeMode.DARK to stringResource(R.string.theme_dark),
                    ThemeMode.AMOLED to stringResource(R.string.theme_amoled),
                    ThemeMode.OLED_BLACK to stringResource(R.string.theme_oled_black)
                ).forEach { (option, label) ->
                    FilterChip(
                        selected = currentTheme == option,
                        onClick = { onThemeSelected(option) },
                        label = { Text(text = label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            SegmentedSettingSection(
                title = stringResource(R.string.settings_section_density),
                options = listOf(
                    DensityMode.COMPACT to stringResource(R.string.density_compact),
                    DensityMode.STANDARD to stringResource(R.string.density_standard),
                    DensityMode.COMFORTABLE to stringResource(R.string.density_comfortable)
                ),
                selected = currentDensity,
                onSelect = onDensitySelected
            )

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SegmentedSettingSection(
                title = stringResource(R.string.settings_section_notifications),
                subtitle = stringResource(R.string.settings_notify_batch_completion),
                options = listOf(
                    NotificationPreference.SOUND to stringResource(R.string.settings_notify_sound),
                    NotificationPreference.VIBRATION to stringResource(R.string.settings_notify_vibration),
                    NotificationPreference.SILENT to stringResource(R.string.settings_notify_silent)
                ),
                selected = currentBatchNotificationPreference,
                onSelect = onBatchNotificationSelected
            )

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            SettingsSectionHeader(title = stringResource(R.string.settings_section_export_metadata))
            ListItem(
                headlineContent = { Text(stringResource(R.string.setting_export_csv_title)) },
                supportingContent = { Text(stringResource(R.string.setting_export_csv_desc)) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { onExportCsv(); onDismiss() }
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.setting_export_json_title)) },
                supportingContent = { Text(stringResource(R.string.setting_export_json_desc)) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { onExportJson(); onDismiss() }
            )

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            var expandedLanguage by remember { mutableStateOf(false) }
            val context = LocalContext.current
            val localeManager = remember(context) { context.getSystemService(LocaleManager::class.java) }
            val rawLangTag = if (localeManager != null) {
                val appLocales = localeManager.applicationLocales
                if (appLocales.isEmpty) "" else (appLocales.toLanguageTags().split(",").firstOrNull() ?: "")
            } else {
                val currentLocales = AppCompatDelegate.getApplicationLocales()
                if (currentLocales.isEmpty) "" else (currentLocales.toLanguageTags().split(",").firstOrNull() ?: "")
            }
            val currentLangTag = if (rawLangTag.equals("in", ignoreCase = true)) "id" else rawLangTag
            val languageOptions = listOf(
                "" to stringResource(R.string.language_system_default),
                "en" to stringResource(R.string.language_en),
                "zh-TW" to stringResource(R.string.language_zh_tw),
                "zh-CN" to stringResource(R.string.language_zh_cn),
                "ja" to stringResource(R.string.language_ja),
                "ko" to stringResource(R.string.language_ko),
                "es" to stringResource(R.string.language_es),
                "pt-BR" to stringResource(R.string.language_pt_br),
                "de" to stringResource(R.string.language_de),
                "fr" to stringResource(R.string.language_fr),
                "id" to stringResource(R.string.language_id)
            )
            val currentLanguageLabel = languageOptions.firstOrNull { (tag, _) ->
                tag.equals(currentLangTag, ignoreCase = true)
            }?.second ?: stringResource(R.string.language_system_default)

            ListItem(
                headlineContent = { Text(stringResource(R.string.settings_section_language)) },
                supportingContent = { Text(currentLanguageLabel) },
                trailingContent = { Icon(painterResource(R.drawable.ic_m3_arrow_drop_down), contentDescription = stringResource(R.string.settings_section_language)) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { expandedLanguage = !expandedLanguage }
            )
            if (expandedLanguage) {
                languageOptions.forEach { (tag, label) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        trailingContent = {
                            if (tag.equals(currentLangTag, ignoreCase = true)) {
                                Text(stringResource(R.string.symbol_checkmark), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        },
                        colors = transparentListColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 32.dp)
                            .clickable {
                                if (localeManager != null) {
                                    localeManager.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                                } else {
                                    val localeList = if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
                                    AppCompatDelegate.setApplicationLocales(localeList)
                                }
                                expandedLanguage = false
                            }
                            .semantics { role = Role.RadioButton }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            SettingsSectionHeader(title = stringResource(R.string.settings_section_privacy))
            ListItem(
                headlineContent = { Text(stringResource(R.string.settings_screenshot_protection)) },
                supportingContent = { Text(stringResource(R.string.settings_screenshot_protection_desc)) },
                trailingContent = { Switch(checked = screenshotProtectionEnabled, onCheckedChange = onScreenshotProtectionToggled) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { onScreenshotProtectionToggled(!screenshotProtectionEnabled) }
            )

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            SettingsSectionHeader(title = stringResource(R.string.settings_section_storage))

            var showSafDialog by remember { mutableStateOf(false) }
            val persistedCount = remember(showSafDialog) { context.contentResolver.persistedUriPermissions.size }

            ListItem(
                headlineContent = { Text(stringResource(R.string.setting_granted_folders_title)) },
                supportingContent = { Text(stringResource(R.string.setting_granted_folders_count, persistedCount)) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { showSafDialog = true }
            )
            if (showSafDialog) {
                SafPermissionsDialog(onDismiss = { showSafDialog = false })
            }

            var expandedAutoLock by remember { mutableStateOf(false) }
            val autoLockOptions = listOf(
                60000L to stringResource(R.string.auto_lock_1_min),
                300000L to stringResource(R.string.auto_lock_5_min),
                900000L to stringResource(R.string.auto_lock_15_min),
                -1L to stringResource(R.string.auto_lock_never)
            )
            val currentAutoLockLabel = autoLockOptions.firstOrNull { it.first == currentAutoLockDuration }?.second
                ?: stringResource(R.string.auto_lock_never)

            ListItem(
                headlineContent = { Text(stringResource(R.string.setting_auto_lock_title)) },
                supportingContent = { Text(currentAutoLockLabel) },
                trailingContent = { Icon(painterResource(R.drawable.ic_m3_arrow_drop_down), contentDescription = stringResource(R.string.cd_select_auto_lock)) },
                colors = transparentListColors,
                modifier = Modifier.fillMaxWidth().clickable { expandedAutoLock = !expandedAutoLock }
            )
            if (expandedAutoLock) {
                autoLockOptions.forEach { (duration, label) ->
                    ListItem(
                        headlineContent = { Text(label) },
                        trailingContent = {
                            if (currentAutoLockDuration == duration || (duration == -1L && currentAutoLockDuration <= 0)) {
                                Text(stringResource(R.string.symbol_checkmark), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        },
                        colors = transparentListColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 32.dp)
                            .clickable { onAutoLockDurationSelected(duration); expandedAutoLock = false }
                            .semantics { role = Role.RadioButton }
                    )
                }
            }
        }
    }
}
