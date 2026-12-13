package com.dizzydizzyk.kggdecrypt

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.dizzydizzyk.kggdecrypt.ui.DecryptAppShell
import com.dizzydizzyk.kggdecrypt.ui.DecryptWorkspaceViewModel
import com.dizzydizzyk.kggdecrypt.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    private val workspaceVm: DecryptWorkspaceViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            consumeLaunchIntent(intent, switchToDecrypt = false)
        }

        setContent {
            AppTheme {
                val state by workspaceVm.state.collectAsState()
                val scanState by workspaceVm.scanState.collectAsState()
                val dbState by workspaceVm.dbState.collectAsState()
                val decryptTabRequests by workspaceVm.decryptTabRequests.collectAsState()

                val trackPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments(),
                ) { uris ->
                    workspaceVm.enqueueTracks(uris)
                }

                val directoryPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocumentTree(),
                ) { treeUri ->
                    if (treeUri != null) {
                        workspaceVm.scanDirectory(treeUri)
                    }
                }

                val vaultPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument(),
                ) { uri ->
                    if (uri != null) {
                        workspaceVm.attachVaultFile(uri)
                    }
                }

                val exportJsonLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/json"),
                ) { uri ->
                    if (uri != null) {
                        workspaceVm.exportDatabaseJson(uri)
                    }
                }

                val exportDbLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
                ) { uri ->
                    if (uri != null) {
                        workspaceVm.exportDatabaseFile(uri)
                    }
                }

                DecryptAppShell(
                    state = state,
                    scanState = scanState,
                    dbState = dbState,
                    decryptTabRequests = decryptTabRequests,
                    onAddTracks = { trackPicker.launch(arrayOf("*/*")) },
                    onRemoveTrack = workspaceVm::dequeueTrack,
                    onClearTracks = workspaceVm::clearQueue,
                    onDismissSummary = workspaceVm::dismissSummary,
                    onRunBatch = workspaceVm::runBatch,
                    onAbortBatch = workspaceVm::abortBatch,
                    onChooseScanDirectory = { directoryPicker.launch(scanState.treeUri) },
                    onRescanDirectory = workspaceVm::rescanDirectory,
                    onToggleScannedSelection = workspaceVm::toggleScannedSelection,
                    onSelectAllScanned = workspaceVm::selectAllScanned,
                    onClearScannedSelection = workspaceVm::clearScannedSelection,
                    onFetchScannedEkeys = { workspaceVm.fetchEkeysForScanned() },
                    onFetchSingleScannedEkey = { uri -> workspaceVm.fetchEkeysForScanned(uri) },
                    onConvertScanned = { workspaceVm.convertScanned() },
                    onConvertSingleScanned = { uri -> workspaceVm.convertScanned(uri) },
                    onAbortScanOperation = workspaceVm::abortScanOperation,
                    onDatabaseQueryChange = workspaceVm::updateDatabaseQuery,
                    onDeleteDatabaseEntry = workspaceVm::deleteDatabaseEntry,
                    onClearDatabase = workspaceVm::clearDatabase,
                    onExportDatabaseJson = { exportJsonLauncher.launch("kgg_ekeys.json") },
                    onExportDatabaseFile = { exportDbLauncher.launch("ekey_vault.db") },
                    onDismissDatabaseMessage = workspaceVm::dismissDatabaseMessage,
                    onEditConfig = workspaceVm::editConfig,
                    onChooseVault = { vaultPicker.launch(arrayOf("*/*")) },
                    onDetachVault = workspaceVm::detachVaultFile,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLaunchIntent(intent, switchToDecrypt = true)
    }

    private fun consumeLaunchIntent(intent: Intent?, switchToDecrypt: Boolean) {
        if (intent == null) return
        val incoming = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(readParcelableExtra(intent, Intent.EXTRA_STREAM))
                .ifEmpty { readClipDataUris(intent) }
            Intent.ACTION_SEND_MULTIPLE -> readParcelableListExtra(intent, Intent.EXTRA_STREAM)
                .ifEmpty { readClipDataUris(intent) }
            else -> emptyList()
        }
        if (incoming.isNotEmpty()) {
            workspaceVm.enqueueTracks(incoming)
            if (switchToDecrypt) {
                workspaceVm.requestDecryptTab()
            }
        }
    }

    private fun readClipDataUris(intent: Intent): List<Uri> {
        val clip = intent.clipData ?: return emptyList()
        return buildList(clip.itemCount) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let(::add)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readParcelableExtra(intent: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }

    @Suppress("DEPRECATION")
    private fun readParcelableListExtra(intent: Intent, key: String): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(key).orEmpty()
        }
}
