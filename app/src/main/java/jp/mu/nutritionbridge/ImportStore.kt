package jp.mu.nutritionbridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One imported entry, as shown in the history list and used by undo. */
data class ImportLogEntry(
    val entryId: String,
    val recordId: String,
    val name: String?,
    val mealTimeIso: String,
    val importedAtMillis: Long,
)

/**
 * One diagnostics entry (v0.3): a failure the user — or whoever debugs
 * their device — can read in the app. Insert failures record the full
 * exception class and message; a missing permission is recorded as its
 * own kind, because "writes don't work" was undiagnosable in v0.2.
 */
data class DiagEntry(
    val atMillis: Long,
    val kind: String,
    val detail: String,
)

/** Diagnostics kind: an insert was attempted and Health Connect threw. */
const val DIAG_INSERT_FAILED = "insert_failed"

/** Diagnostics kind: an import pass found the write permission missing. */
const val DIAG_PERMISSION_MISSING = "permission_missing"

/** Diagnostics kind: a relay file failed validation and was left in place. */
const val DIAG_VALIDATION_FAILED = "validation_failed"

/**
 * Diagnostics kind (v0.2–v0.4, no longer written): the Drive path's
 * re-authorization state. Kept so diagnostics entries recorded by older
 * installs still render with a label instead of a raw kind string.
 */
const val DIAG_REAUTH_REQUIRED = "reauth_required"

/**
 * Local bookkeeping, kept in SharedPreferences as small JSON values.
 *
 * Holds the picked folder URI, the set of already-processed entry UUIDs
 * (the local half of idempotency; the other half is the Health Connect
 * clientRecordId), and the import log that powers the history list and
 * per-entry undo. No nutrition data itself is stored here beyond the meal
 * name and time needed to label a history row.
 */
class ImportStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var folderUri: String?
        get() = prefs.getString(KEY_FOLDER_URI, null)
        set(value) {
            prefs.edit().putString(KEY_FOLDER_URI, value).apply()
        }

    var folderLabel: String?
        get() = prefs.getString(KEY_FOLDER_LABEL, null)
        set(value) {
            prefs.edit().putString(KEY_FOLDER_LABEL, value).apply()
        }

    fun isProcessed(entryId: String): Boolean = processedIds().contains(entryId)

    fun processedIds(): Set<String> {
        val raw = prefs.getString(KEY_PROCESSED, null) ?: return emptySet()
        val array = JSONArray(raw)
        return (0 until array.length()).map { array.getString(it) }.toSet()
    }

    /** Marks an entry processed and appends its import-log row atomically. */
    fun recordImport(entry: ImportLogEntry) {
        val ids = processedIds() + entry.entryId
        val idsJson = JSONArray().apply { ids.forEach { put(it) } }.toString()
        val log = logEntries().toMutableList()
        log.removeAll { it.entryId == entry.entryId }
        log.add(0, entry)
        prefs
            .edit()
            .putString(KEY_PROCESSED, idsJson)
            .putString(KEY_LOG, encodeLog(log))
            .apply()
    }

    /** Removes an entry from the log (after a successful undo). */
    fun removeFromLog(entryId: String) {
        val log = logEntries().filterNot { it.entryId == entryId }
        prefs.edit().putString(KEY_LOG, encodeLog(log)).apply()
    }

    fun logEntries(): List<ImportLogEntry> {
        val raw = prefs.getString(KEY_LOG, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            ImportLogEntry(
                entryId = obj.getString("entryId"),
                recordId = obj.getString("recordId"),
                name = obj.optString("name").ifEmpty { null },
                mealTimeIso = obj.optString("mealTimeIso"),
                importedAtMillis = obj.optLong("importedAtMillis"),
            )
        }
    }

    var lastResult: String?
        get() = prefs.getString(KEY_LAST_RESULT, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_RESULT, value).apply()
        }

    // --- Setup progress (v0.3 wizard) ---

    /** True once the user has tapped through the welcome screen. */
    var welcomeSeen: Boolean
        get() = prefs.getBoolean(KEY_WELCOME_SEEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WELCOME_SEEN, value).apply()
        }

    // --- Diagnostics (v0.3) ---

    /** Appends one diagnostics entry, keeping only the newest [MAX_DIAG]. */
    fun addDiagnostic(kind: String, detail: String) {
        val entries =
            (listOf(DiagEntry(System.currentTimeMillis(), kind, detail)) + diagEntries())
                .take(MAX_DIAG)
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject().apply {
                    put("at", entry.atMillis)
                    put("kind", entry.kind)
                    put("detail", entry.detail)
                }
            )
        }
        prefs.edit().putString(KEY_DIAG, array.toString()).apply()
    }

    fun diagEntries(): List<DiagEntry> {
        val raw = prefs.getString(KEY_DIAG, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            DiagEntry(
                atMillis = obj.optLong("at"),
                kind = obj.optString("kind"),
                detail = obj.optString("detail"),
            )
        }
    }

    // --- SAF move fallback (v0.5) ---

    /**
     * Document ids of files that were imported but could not be moved
     * out of the inbox (the provider refused both move and delete — the
     * Drive DocumentsProvider is the expected case). Such a file stays
     * in the inbox; passes skip it by document id before reading it, so
     * it is never imported twice. The entry-UUID dedupe above remains
     * the primary guarantee; this set only keeps the leftover file cheap
     * and silent.
     */
    fun isDocImported(docId: String): Boolean = importedDocIds().contains(docId)

    fun importedDocIds(): Set<String> {
        val raw = prefs.getString(KEY_IMPORTED_DOC_IDS, null) ?: return emptySet()
        val array = JSONArray(raw)
        return (0 until array.length()).map { array.getString(it) }.toSet()
    }

    fun markDocImported(docId: String) {
        val ids = importedDocIds() + docId
        val idsJson = JSONArray().apply { ids.forEach { put(it) } }.toString()
        prefs.edit().putString(KEY_IMPORTED_DOC_IDS, idsJson).apply()
    }

    /**
     * File keys (SAF document ids) whose validation failure has already
     * been surfaced (notification / result line / diagnostics). A
     * rejected file stays in the inbox so it can be fixed in place;
     * this set keeps it from being re-reported on every background pass.
     */
    fun notifiedRejectedIds(): Set<String> {
        val raw = prefs.getString(KEY_NOTIFIED_REJECTED, null) ?: return emptySet()
        val array = JSONArray(raw)
        return (0 until array.length()).map { array.getString(it) }.toSet()
    }

    fun markRejectedNotified(fileKey: String) {
        val ids = notifiedRejectedIds() + fileKey
        val idsJson = JSONArray().apply { ids.forEach { put(it) } }.toString()
        prefs.edit().putString(KEY_NOTIFIED_REJECTED, idsJson).apply()
    }

    /** Throttle state for background problem notifications. */
    var lastProblemKey: String?
        get() = prefs.getString(KEY_LAST_PROBLEM_KEY, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_PROBLEM_KEY, value).apply()
        }

    var lastProblemNotifiedAtMillis: Long
        get() = prefs.getLong(KEY_LAST_PROBLEM_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_PROBLEM_AT, value).apply()
        }

    private fun encodeLog(entries: List<ImportLogEntry>): String {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject().apply {
                    put("entryId", entry.entryId)
                    put("recordId", entry.recordId)
                    put("name", entry.name ?: "")
                    put("mealTimeIso", entry.mealTimeIso)
                    put("importedAtMillis", entry.importedAtMillis)
                }
            )
        }
        return array.toString()
    }

    private companion object {
        const val PREFS_NAME = "nutrition_bridge"
        const val KEY_FOLDER_URI = "folder_uri"
        const val KEY_FOLDER_LABEL = "folder_label"
        const val KEY_PROCESSED = "processed_ids"
        const val KEY_LOG = "import_log"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_IMPORTED_DOC_IDS = "saf_imported_doc_ids"
        const val KEY_NOTIFIED_REJECTED = "notified_rejected_ids"
        const val KEY_LAST_PROBLEM_KEY = "last_problem_key"
        const val KEY_LAST_PROBLEM_AT = "last_problem_notified_at"
        const val KEY_WELCOME_SEEN = "welcome_seen"
        const val KEY_DIAG = "diagnostics"
        const val MAX_DIAG = 50
    }
}
