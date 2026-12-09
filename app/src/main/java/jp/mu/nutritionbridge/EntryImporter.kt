package jp.mu.nutritionbridge

/** Outcome of importing one relay file's text. */
sealed interface EntryOutcome {
    data class Imported(val logEntry: ImportLogEntry) : EntryOutcome

    /** The entry UUID was already processed; nothing was inserted. */
    object SkippedAlreadyProcessed : EntryOutcome

    /** Validation failed; [reason] is human-readable and safe to show. */
    data class Rejected(val reason: String) : EntryOutcome
}

/**
 * The shared import core: parse + validate one relay file, dedupe by entry
 * UUID, insert into Health Connect, and record the import for history and
 * undo. Used by the SAF folder importer (the only transport since v0.5).
 *
 * v0.3 diagnosability: before inserting, the Nutrition write permission
 * is verified against the actually-granted set. A missing permission is
 * recorded in the diagnostics log as its own kind and reported as a
 * rejection — the insert is never attempted blindly (in v0.2 a missing
 * permission surfaced, if at all, as an opaque failure). A failed insert
 * records the full exception class and message in the diagnostics log so
 * the exact cause is readable in the app on the user's device.
 */
class EntryImporter(
    private val store: ImportStore,
    private val writer: HealthConnectWriter,
) {
    suspend fun importText(text: String): EntryOutcome {
        val entry =
            try {
                MealEntry.parse(text)
            } catch (e: Exception) {
                return EntryOutcome.Rejected(e.message ?: e.javaClass.simpleName)
            }
        if (store.isProcessed(entry.id)) {
            return EntryOutcome.SkippedAlreadyProcessed
        }
        if (!writer.isAvailable) {
            val detail = "sdkStatus=${writer.sdkStatus}"
            store.addDiagnostic(DIAG_PERMISSION_MISSING, detail)
            return EntryOutcome.Rejected("Health Connect is not available ($detail)")
        }
        if (!writer.hasWritePermission()) {
            store.addDiagnostic(
                DIAG_PERMISSION_MISSING,
                "entry=${entry.id} name=${entry.name ?: ""}",
            )
            return EntryOutcome.Rejected(
                "Health Connect write permission is not granted (WRITE_NUTRITION)"
            )
        }
        val recordId =
            try {
                writer.insert(entry)
            } catch (e: Exception) {
                val detail =
                    "entry=${entry.id} name=${entry.name ?: ""} " +
                        "error=${e.javaClass.name}: ${e.message ?: "(no message)"}"
                store.addDiagnostic(DIAG_INSERT_FAILED, detail)
                return EntryOutcome.Rejected("insert failed: $detail")
            }
        val logEntry =
            ImportLogEntry(
                entryId = entry.id,
                recordId = recordId,
                name = entry.name,
                mealTimeIso = entry.startTime.toString(),
                importedAtMillis = System.currentTimeMillis(),
            )
        store.recordImport(logEntry)
        return EntryOutcome.Imported(logEntry)
    }
}
