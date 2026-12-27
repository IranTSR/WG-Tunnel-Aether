package com.zaneschepke.wireguardautotunnel.ui.screens.tunnels.splittunnel.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zaneschepke.wireguardautotunnel.R
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryKind
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitEntryParser
import com.zaneschepke.wireguardautotunnel.domain.model.SiteSplitMode
import com.zaneschepke.wireguardautotunnel.ui.common.button.SurfaceRow
import com.zaneschepke.wireguardautotunnel.ui.common.label.GroupLabel
import com.zaneschepke.wireguardautotunnel.ui.common.sheet.CustomBottomSheet
import com.zaneschepke.wireguardautotunnel.ui.common.sheet.SheetOption
import com.zaneschepke.wireguardautotunnel.ui.common.text.DescriptionText

@Composable
fun SiteSplitSection(
    mode: SiteSplitMode,
    entries: List<String>,
    invalidEntry: String?,
    onModeChange: (SiteSplitMode) -> Unit,
    onAddEntries: (String) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var showModeSheet by rememberSaveable { mutableStateOf(false) }

    if (showModeSheet) {
        SiteSplitModeBottomSheet(
            activeMode = mode,
            onModeChange = onModeChange,
            onDismiss = { showModeSheet = false },
        )
    }

    val submitInput = {
        val trimmed = input.trim()
        if (trimmed.isNotEmpty()) {
            onAddEntries(trimmed)
            input = ""
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SurfaceRow(
            leading = { Icon(mode.icon(), contentDescription = null) },
            trailing = { iconMod ->
                IconButton(onClick = { showModeSheet = true }, modifier = iconMod) {
                    Icon(
                        Icons.Outlined.ExpandMore,
                        contentDescription = stringResource(R.string.select),
                    )
                }
            },
            title = stringResource(R.string.site_split_mode),
            description = { DescriptionText(mode.label()) },
            onClick = { showModeSheet = true },
        )

        if (mode != SiteSplitMode.ALL) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GroupLabel(
                    stringResource(
                        when (mode) {
                            SiteSplitMode.INCLUDE -> R.string.site_split_include_list_title
                            SiteSplitMode.EXCLUDE -> R.string.site_split_exclude_list_title
                            SiteSplitMode.ALL -> R.string.site_split_exclude_list_title
                        },
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            if (invalidEntry != null) onClearError()
                        },
                        placeholder = {
                            Text(stringResource(R.string.site_split_input_hint))
                        },
                        supportingText = {
                            if (invalidEntry != null) {
                                Text(
                                    text =
                                        stringResource(
                                            R.string.site_split_invalid_entry,
                                            invalidEntry,
                                        ),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                Text(stringResource(R.string.site_split_resolve_note))
                            }
                        },
                        isError = invalidEntry != null,
                        singleLine = true,
                        keyboardOptions =
                            KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions = KeyboardActions(onDone = { submitInput() }),
                        modifier = Modifier.weight(1f),
                    )
                    FilledIconButton(
                        onClick = submitInput,
                        enabled = input.isNotBlank(),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.site_split_add),
                        )
                    }
                }
            }

            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.site_split_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(entries, key = { it }) { entry ->
                        val kind = SiteSplitEntryParser.parse(entry)?.kind
                        val isIp =
                            kind != null && kind != SiteSplitEntryKind.DOMAIN
                        SurfaceRow(
                            leading = {
                                Icon(
                                    imageVector =
                                        if (isIp) Icons.Outlined.Router
                                        else Icons.Outlined.Language,
                                    contentDescription = null,
                                )
                            },
                            title = entry,
                            description = {
                                DescriptionText(
                                    stringResource(
                                        when (kind) {
                                            SiteSplitEntryKind.IPV4,
                                            SiteSplitEntryKind.IPV4_CIDR ->
                                                R.string.site_split_type_ipv4
                                            SiteSplitEntryKind.IPV6,
                                            SiteSplitEntryKind.IPV6_CIDR ->
                                                R.string.site_split_type_ipv6
                                            SiteSplitEntryKind.DOMAIN,
                                            null -> R.string.site_split_type_domain
                                        },
                                    ),
                                )
                            },
                            trailing = { iconMod ->
                                IconButton(
                                    onClick = { onRemoveEntry(entry) },
                                    modifier = iconMod,
                                ) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription =
                                            stringResource(R.string.site_split_remove),
                                    )
                                }
                            },
                            onClick = {},
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteSplitModeBottomSheet(
    activeMode: SiteSplitMode,
    onModeChange: (SiteSplitMode) -> Unit,
    onDismiss: () -> Unit,
) {
    CustomBottomSheet(
        SiteSplitMode.entries.map { mode ->
            SheetOption(
                leadingIcon = mode.icon(),
                label = mode.label(),
                onClick = {
                    onDismiss()
                    onModeChange(mode)
                },
                description = mode.description(),
                selected = activeMode == mode,
            )
        },
        title = stringResource(R.string.site_split_mode),
        description = stringResource(R.string.site_split_mode_desc),
    ) {
        onDismiss()
    }
}

@Composable
private fun SiteSplitMode.label(): String =
    stringResource(
        when (this) {
            SiteSplitMode.ALL -> R.string.site_split_all_label
            SiteSplitMode.INCLUDE -> R.string.site_split_include_label
            SiteSplitMode.EXCLUDE -> R.string.site_split_exclude_label
        },
    )

@Composable
private fun SiteSplitMode.description(): String =
    stringResource(
        when (this) {
            SiteSplitMode.ALL -> R.string.site_split_all_desc
            SiteSplitMode.INCLUDE -> R.string.site_split_include_desc
            SiteSplitMode.EXCLUDE -> R.string.site_split_exclude_desc
        },
    )

private fun SiteSplitMode.icon(): ImageVector =
    when (this) {
        SiteSplitMode.ALL -> Icons.Outlined.Public
        SiteSplitMode.INCLUDE -> Icons.Outlined.VpnKey
        SiteSplitMode.EXCLUDE -> Icons.Outlined.LockOpen
    }
