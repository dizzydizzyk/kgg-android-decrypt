package com.dizzydizzyk.kggdecrypt.ui

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.dizzydizzyk.kggdecrypt.service.DecryptConfig
import com.dizzydizzyk.kggdecrypt.ui.screens.DirectoryScanScreen
import com.dizzydizzyk.kggdecrypt.ui.screens.EkeyDatabaseScreen
import com.dizzydizzyk.kggdecrypt.ui.screens.PreferencesScreen
import com.dizzydizzyk.kggdecrypt.ui.screens.WorkspaceScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DecryptAppShell(
    state: WorkspaceState,
    scanState: DirectoryScanState,
    dbState: EkeyDatabaseState,
    decryptTabRequests: Int = 0,
    onAddTracks: () -> Unit,
    onRemoveTrack: (Uri) -> Unit,
    onClearTracks: () -> Unit,
    onDismissSummary: () -> Unit,
    onRunBatch: () -> Unit,
    onAbortBatch: () -> Unit,
    onChooseScanDirectory: () -> Unit,
    onRescanDirectory: () -> Unit,
    onToggleScannedSelection: (Uri) -> Unit,
    onSelectAllScanned: () -> Unit,
    onClearScannedSelection: () -> Unit,
    onFetchScannedEkeys: () -> Unit,
    onFetchSingleScannedEkey: (Uri) -> Unit,
    onConvertScanned: () -> Unit,
    onConvertSingleScanned: (Uri) -> Unit,
    onAbortScanOperation: () -> Unit,
    onDatabaseQueryChange: (String) -> Unit,
    onDeleteDatabaseEntry: (String) -> Unit,
    onClearDatabase: () -> Unit,
    onExportDatabaseJson: () -> Unit,
    onExportDatabaseFile: () -> Unit,
    onDismissDatabaseMessage: () -> Unit,
    onEditConfig: ((DecryptConfig) -> DecryptConfig) -> Unit,
    onChooseVault: () -> Unit,
    onDetachVault: () -> Unit,
) {
    var activeTab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(decryptTabRequests) {
        if (decryptTabRequests > 0) {
            activeTab = 0
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (activeTab) {
                            0 -> "解密"
                            1 -> "扫描"
                            2 -> "密钥库"
                            else -> "设置"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    icon = { Icon(Icons.Rounded.LockOpen, contentDescription = null) },
                    label = { Text("解密") },
                )
                NavigationBarItem(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    icon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                    label = { Text("扫描") },
                )
                NavigationBarItem(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    icon = { Icon(Icons.Rounded.Storage, contentDescription = null) },
                    label = { Text("密钥库") },
                )
                NavigationBarItem(
                    selected = activeTab == 3,
                    onClick = { activeTab = 3 },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { contentPadding ->
        when (activeTab) {
            0 -> WorkspaceScreen(
                state = state,
                savedEkeyCount = dbState.totalCount,
                onAddTracks = onAddTracks,
                onRemoveTrack = onRemoveTrack,
                onClearTracks = onClearTracks,
                onDismissSummary = onDismissSummary,
                onRunBatch = onRunBatch,
                onAbortBatch = onAbortBatch,
                onNavigateToScan = { activeTab = 1 },
                onNavigateToDatabase = { activeTab = 2 },
                onNavigateToPreferences = { activeTab = 3 },
                modifier = Modifier.padding(contentPadding),
            )
            1 -> DirectoryScanScreen(
                config = state.config,
                scanState = scanState,
                savedEkeyCount = dbState.totalCount,
                onChooseDirectory = onChooseScanDirectory,
                onRescanDirectory = onRescanDirectory,
                onToggleSelect = onToggleScannedSelection,
                onSelectAll = onSelectAllScanned,
                onClearSelection = onClearScannedSelection,
                onFetchEkeys = onFetchScannedEkeys,
                onFetchSingleEkey = onFetchSingleScannedEkey,
                onConvertSelected = onConvertScanned,
                onConvertSingle = onConvertSingleScanned,
                onAbortOperation = onAbortScanOperation,
                onNavigateToPreferences = { activeTab = 3 },
                modifier = Modifier.padding(contentPadding),
            )
            2 -> EkeyDatabaseScreen(
                dbState = dbState,
                onQueryChange = onDatabaseQueryChange,
                onDeleteEntry = onDeleteDatabaseEntry,
                onClearAll = onClearDatabase,
                onExportJson = onExportDatabaseJson,
                onExportDb = onExportDatabaseFile,
                onDismissMessage = onDismissDatabaseMessage,
                modifier = Modifier.padding(contentPadding),
            )
            else -> PreferencesScreen(
                config = state.config,
                editable = !state.running && !scanState.isBusy,
                onEditConfig = onEditConfig,
                onChooseVault = onChooseVault,
                onDetachVault = onDetachVault,
                modifier = Modifier.padding(contentPadding),
            )
        }
    }
}
