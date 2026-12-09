package jp.mu.nutritionbridge

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wizard shell (v0.3, transport replaced in v0.5).
 *
 * Setup is one step per screen — welcome, Health Connect permission,
 * relay-folder pick — with next/back navigation, and after setup the
 * app opens on a plain status + history screen. Every state of the HC
 * step is explicit: granted, denied (with a path into Health Connect's
 * own settings), provider update required, and provider missing.
 *
 * v0.5: the folder pick (SAF) is the only transport. The user picks the
 * relay folder once — in Google Drive through its DocumentsProvider, or
 * in local storage — and grants a persisted read+write URI permission.
 * There is no Google sign-in and the app requests no OAuth scopes: the
 * v0.2–v0.4 Drive path needed the full Drive scope to see files other
 * clients placed in the inbox, and that restricted scope cannot ship
 * publicly (see BUILD.md).
 *
 * After setup nothing here is needed for imports: [ImportWorker] runs
 * every 15 minutes on its own. Opening the app still syncs once, as a
 * convenience, never as a requirement.
 */
class MainActivity : ComponentActivity() {
    private enum class Screen { WELCOME, HC, FOLDER, HOME }

    private companion object {
        /**
         * The Health Connect provider package. The pinned client
         * (1.1.0-alpha10) keeps its DEFAULT_PROVIDER_PACKAGE_NAME
         * constant internal to Kotlin, so the value — verified against
         * the AAR — is spelled out here.
         */
        const val HC_PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
    }

    private lateinit var store: ImportStore
    private lateinit var writer: HealthConnectWriter
    private lateinit var container: FrameLayout

    private var currentScreen: Screen = Screen.WELCOME

    /** Set when the HC permission request returned without the grant. */
    private var hcDenied = false

    /** True while the folder screen was opened from home (change folder). */
    private var folderReturnToHome = false

    /** Message from the last folder preparation attempt, if it failed. */
    private var folderError: String? = null

    /** Guards against overlapping syncs (onResume + button + setup). */
    private var syncRunning = false

    // Home-screen views (valid only while HOME is shown).
    private var homeSyncButton: Button? = null

    private val permissionLauncher =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
            // The returned set is the ground truth for this request;
            // check it instead of assuming the tap meant "granted"
            // (v0.2 ignored the result entirely, so a denial looked
            // exactly like nothing happening).
            val ok = HealthConnectWriter.REQUIRED_PERMISSIONS.all { it in granted }
            hcDenied = !ok
            if (ok) {
                if (store.folderUri != null) {
                    showScreen(Screen.HOME)
                } else {
                    showScreen(Screen.FOLDER)
                }
            } else if (currentScreen == Screen.HC) {
                bindHcScreen(container.getChildAt(0))
            }
        }

    private val folderLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                onFolderPicked(uri)
            } else if (currentScreen == Screen.FOLDER) {
                bindFolderScreen(container.getChildAt(0))
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Granted or not, nothing else depends on it: alerts are a
            // courtesy on top of the in-app last-result line.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        container = findViewById(R.id.screenContainer)
        store = ImportStore(this)
        writer = HealthConnectWriter(this)
        Notifier.ensureChannel(this)

        // Keep the periodic background import scheduled for returning
        // users (UPDATE policy also migrates older cadences; schedule()
        // cancels the retired Drive-named work).
        if (store.folderUri != null) {
            ImportWorker.schedule(this)
        }

        lifecycleScope.launch {
            showScreen(decideInitialScreen())
            maybeAutoSync()
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-bind so changes made outside the app (permission granted in
        // Health Connect settings) show up. Skipped mid-sync: rebinding
        // would reset the sync button.
        if (!syncRunning && container.childCount > 0) {
            showScreen(currentScreen)
        }
    }

    private suspend fun decideInitialScreen(): Screen {
        if (!store.welcomeSeen) return Screen.WELCOME
        if (!writer.hasWritePermission()) return Screen.HC
        if (store.folderUri == null) return Screen.FOLDER
        return Screen.HOME
    }

    // --- Screen management -------------------------------------------------

    private fun showScreen(screen: Screen) {
        currentScreen = screen
        val layout =
            when (screen) {
                Screen.WELCOME -> R.layout.screen_welcome
                Screen.HC -> R.layout.screen_hc
                Screen.FOLDER -> R.layout.screen_folder
                Screen.HOME -> R.layout.screen_home
            }
        val view = LayoutInflater.from(this).inflate(layout, container, false)
        container.removeAllViews()
        container.addView(view)
        when (screen) {
            Screen.WELCOME -> bindWelcomeScreen(view)
            Screen.HC -> bindHcScreen(view)
            Screen.FOLDER -> bindFolderScreen(view)
            Screen.HOME -> bindHomeScreen(view)
        }
    }

    private fun bindWelcomeScreen(view: View) {
        view.findViewById<Button>(R.id.welcomeStartButton).setOnClickListener {
            store.welcomeSeen = true
            showScreen(Screen.HC)
        }
    }

    // --- Screen 2: Health Connect ------------------------------------------

    private fun bindHcScreen(view: View) {
        val body = view.findViewById<TextView>(R.id.hcBody)
        val state = view.findViewById<TextView>(R.id.hcState)
        val action = view.findViewById<Button>(R.id.hcActionButton)
        val settings = view.findViewById<Button>(R.id.hcSettingsButton)
        val next = view.findViewById<Button>(R.id.hcNextButton)
        view.findViewById<Button>(R.id.hcBackButton).setOnClickListener {
            showScreen(Screen.WELCOME)
        }
        next.setOnClickListener { showScreen(Screen.FOLDER) }
        settings.setOnClickListener { openHealthConnectSettings() }

        when (writer.sdkStatus) {
            HealthConnectWriter.SdkStatus.UNAVAILABLE -> {
                body.text = getString(R.string.hc_unavailable_body)
                state.text = getString(R.string.hc_unavailable_title)
                action.text = getString(R.string.hc_open_button)
                action.isEnabled = true
                action.setOnClickListener { openHealthConnectApp() }
                settings.visibility = View.GONE
                next.isEnabled = false
            }
            HealthConnectWriter.SdkStatus.UPDATE_REQUIRED -> {
                body.text = getString(R.string.hc_update_body)
                state.text = getString(R.string.hc_update_title)
                action.text = getString(R.string.hc_update_button)
                action.isEnabled = true
                action.setOnClickListener { openHealthConnectUpdate() }
                settings.visibility = View.GONE
                next.isEnabled = false
            }
            HealthConnectWriter.SdkStatus.AVAILABLE -> {
                body.text = getString(R.string.hc_body)
                action.text = getString(R.string.hc_button)
                action.setOnClickListener {
                    permissionLauncher.launch(HealthConnectWriter.REQUIRED_PERMISSIONS)
                }
                lifecycleScope.launch {
                    val granted = writer.hasWritePermission()
                    if (currentScreen != Screen.HC) return@launch
                    if (granted) {
                        state.text = getString(R.string.hc_done)
                        action.isEnabled = false
                        settings.visibility = View.GONE
                        next.isEnabled = true
                    } else {
                        action.isEnabled = true
                        next.isEnabled = false
                        if (hcDenied) {
                            // A denial is a visible state with a next
                            // step, never a silent no-op.
                            state.text = getString(R.string.hc_denied)
                            settings.visibility = View.VISIBLE
                        } else {
                            state.text = ""
                            settings.visibility = View.GONE
                        }
                    }
                }
            }
        }
    }

    /**
     * Opens Health Connect's own permission screen for this app, for the
     * cases where the in-app request dialog no longer appears (repeated
     * denials). Android 14+ has a dedicated intent; older versions fall
     * back to opening the Health Connect app itself.
     */
    private fun openHealthConnectSettings() {
        if (Build.VERSION.SDK_INT >= 34) {
            val intent =
                Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS")
                    .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // Fall through to opening the app.
            }
        }
        openHealthConnectApp()
    }

    /** Opens the Health Connect provider app, or its Play Store page. */
    private fun openHealthConnectApp() {
        val launch = packageManager.getLaunchIntentForPackage(HC_PROVIDER_PACKAGE)
        if (launch != null) {
            startActivity(launch)
            return
        }
        openHealthConnectUpdate()
    }

    /** Opens the Health Connect provider's Play Store page for updating. */
    private fun openHealthConnectUpdate() {
        val pkg = HC_PROVIDER_PACKAGE
        val intents =
            listOf(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")),
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$pkg"),
                ),
            )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // Try the next form.
            }
        }
        Toast.makeText(this, R.string.hc_update_title, Toast.LENGTH_LONG).show()
    }

    // --- Screen 3: relay folder (SAF) ---------------------------------------

    private fun bindFolderScreen(view: View) {
        val state = view.findViewById<TextView>(R.id.folderState)
        val pick = view.findViewById<Button>(R.id.folderButton)
        val next = view.findViewById<Button>(R.id.folderNextButton)
        view.findViewById<Button>(R.id.folderBackButton).setOnClickListener {
            showScreen(if (folderReturnToHome) Screen.HOME else Screen.HC)
        }
        pick.setOnClickListener { folderLauncher.launch(null) }
        next.text = getString(R.string.nav_done)
        next.setOnClickListener { showScreen(Screen.HOME) }

        val label = store.folderLabel
        val error = folderError
        when {
            error != null -> {
                state.text = getString(R.string.folder_failed, error)
                next.isEnabled = store.folderUri != null
            }
            label != null -> {
                state.text = getString(R.string.folder_done, label)
                next.isEnabled = true
            }
            else -> {
                state.text = getString(R.string.folder_none)
                next.isEnabled = false
            }
        }
    }

    /**
     * A folder was picked: persist read+write access (write is needed to
     * create inbox/ + processed/ and to move drained files), prepare the
     * folder structure, then start background imports and sync once.
     * A pick whose structure cannot be prepared is not stored — the step
     * shows the failure instead of pretending setup finished.
     */
    private fun onFolderPicked(uri: Uri) {
        val flags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            folderError = e.message ?: e.javaClass.simpleName
            if (currentScreen == Screen.FOLDER) {
                bindFolderScreen(container.getChildAt(0))
            }
            return
        }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SafImporter(this@MainActivity, store, writer).prepare(uri)
                }
            } catch (e: Exception) {
                folderError = e.message ?: e.javaClass.simpleName
                if (currentScreen == Screen.FOLDER) {
                    bindFolderScreen(container.getChildAt(0))
                }
                return@launch
            }
            folderError = null
            store.folderUri = uri.toString()
            store.folderLabel =
                DocumentFile.fromTreeUri(this@MainActivity, uri)?.name ?: uri.lastPathSegment
            ImportWorker.schedule(this@MainActivity)
            requestNotificationPermissionIfNeeded()
            folderReturnToHome = false
            showScreen(Screen.HOME)
            maybeAutoSync()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // --- Screen 4: home (status + history + diagnostics) --------------------

    private fun bindHomeScreen(view: View) {
        val statusText = view.findViewById<TextView>(R.id.statusText)
        val folderText = view.findViewById<TextView>(R.id.folderText)
        val lastResultText = view.findViewById<TextView>(R.id.lastResultText)
        val syncButton = view.findViewById<Button>(R.id.syncButton)
        homeSyncButton = syncButton
        syncButton.setOnClickListener { runSync() }
        view.findViewById<Button>(R.id.changeFolderButton).setOnClickListener {
            folderReturnToHome = true
            showScreen(Screen.FOLDER)
        }

        val label = store.folderLabel
        folderText.text =
            if (label != null) getString(R.string.folder_done, label) else ""
        store.lastResult?.let { lastResultText.text = it }

        lifecycleScope.launch {
            val ready =
                writer.isAvailable &&
                    writer.hasWritePermission() &&
                    store.folderUri != null
            statusText.text =
                if (ready) getString(R.string.status_ready) else getString(R.string.status_not_ready)
            syncButton.isEnabled = ready && !syncRunning
        }
        renderHistory(view.findViewById(R.id.historyList))
        renderDiagnostics(view.findViewById(R.id.diagList))
    }

    private fun renderHistory(list: LinearLayout) {
        list.removeAllViews()
        val entries = store.logEntries()
        if (entries.isEmpty()) {
            val empty = TextView(this)
            empty.text = getString(R.string.history_empty)
            list.addView(empty)
            return
        }
        for (entry in entries) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.layoutParams =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            row.setPadding(0, 8, 0, 8)

            val label = TextView(this)
            label.layoutParams =
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            label.text =
                getString(
                    R.string.history_item,
                    entry.name ?: entry.entryId,
                    entry.mealTimeIso,
                )
            row.addView(label)

            val undo = Button(this)
            undo.text = getString(R.string.undo_button)
            undo.setOnClickListener { undoEntry(entry) }
            row.addView(undo)

            list.addView(row)
        }
    }

    private fun renderDiagnostics(list: LinearLayout) {
        list.removeAllViews()
        val entries = store.diagEntries()
        if (entries.isEmpty()) {
            val empty = TextView(this)
            empty.text = getString(R.string.diag_empty)
            list.addView(empty)
            return
        }
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        for (entry in entries) {
            val label = TextView(this)
            label.layoutParams =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            label.setPadding(0, 8, 0, 8)
            val kindText =
                when (entry.kind) {
                    DIAG_INSERT_FAILED -> getString(R.string.diag_insert_failed)
                    DIAG_PERMISSION_MISSING ->
                        getString(R.string.diag_permission_missing)
                    DIAG_VALIDATION_FAILED ->
                        getString(R.string.diag_validation_failed)
                    DIAG_REAUTH_REQUIRED -> getString(R.string.diag_reauth_required)
                    else -> entry.kind
                }
            label.text =
                getString(
                    R.string.diag_item,
                    "${format.format(Date(entry.atMillis))} — $kindText",
                    entry.detail,
                )
            list.addView(label)
        }
    }

    private fun undoEntry(entry: ImportLogEntry) {
        lifecycleScope.launch {
            try {
                writer.delete(entry.recordId, entry.entryId)
                store.removeFromLog(entry.entryId)
                Toast.makeText(this@MainActivity, R.string.undo_done, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                store.addDiagnostic(
                    DIAG_INSERT_FAILED,
                    "undo entry=${entry.entryId} " +
                        "error=${e.javaClass.name}: ${e.message ?: "(no message)"}",
                )
                Toast.makeText(this@MainActivity, R.string.undo_failed, Toast.LENGTH_SHORT).show()
            }
            if (currentScreen == Screen.HOME) {
                showScreen(Screen.HOME)
            }
        }
    }

    // --- Sync ----------------------------------------------------------------

    private fun maybeAutoSync() {
        if (syncRunning) return
        lifecycleScope.launch {
            if (writer.hasWritePermission() && store.folderUri != null) {
                runSync()
            }
        }
    }

    /** The home screen's "Import now" action, and the on-open convenience sync. */
    private fun runSync() {
        if (syncRunning) return
        val folderUriString = store.folderUri ?: return
        syncRunning = true
        homeSyncButton?.isEnabled = false
        homeSyncButton?.text = getString(R.string.syncing)
        lifecycleScope.launch {
            val summary =
                try {
                    val result =
                        withContext(Dispatchers.IO) {
                            SafImporter(this@MainActivity, store, writer)
                                .sync(Uri.parse(folderUriString))
                        }
                    ImportWorker.buildSummary(this@MainActivity, result)
                } catch (e: Exception) {
                    getString(R.string.result_failed, e.message ?: e.javaClass.simpleName)
                }
            finishSync(summary)
        }
    }

    private fun finishSync(summary: String) {
        store.lastResult = summary
        syncRunning = false
        homeSyncButton?.text = getString(R.string.sync_button)
        if (currentScreen == Screen.HOME) {
            showScreen(Screen.HOME)
        }
    }
}
