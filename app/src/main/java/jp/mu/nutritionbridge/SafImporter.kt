package jp.mu.nutritionbridge

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile

/** Outcome of one SAF sync pass over the picked folder. */
data class SafSyncResult(
    val imported: List<ImportLogEntry>,
    val skippedAlreadyProcessed: Int,
    /** "name: reason" lines for files rejected this pass (first time only). */
    val rejected: List<String>,
    /**
     * Files that imported fine but could not be moved out of the inbox.
     * They stay in the inbox, deduplicated by document id, so they are
     * never re-imported — but the user hears about each once.
     */
    val moveFailures: List<String>,
) {
    val importedCount: Int
        get() = imported.size

    val hasAnomaly: Boolean
        get() = rejected.isNotEmpty() || moveFailures.isNotEmpty()
}

/**
 * The SAF relay path (v0.5; the transport v0.1 started with, now the only
 * one). The user picks the relay folder once — it may live in Google
 * Drive through its DocumentsProvider, or in local storage — and grants
 * a persisted read+write URI permission. This importer drains the
 * folder's `inbox/` subfolder into Health Connect and moves each drained
 * file into `processed/`, creating both subfolders when they are absent.
 *
 * No Google sign-in, no OAuth, no network stack of our own: all access
 * goes through the picked provider. That is what makes this build
 * shippable publicly — the v0.2–v0.4 Drive path needed the full Drive
 * OAuth scope (a restricted scope) to see files other clients placed in
 * the inbox, and that scope cannot pass public verification for this
 * app type (see SPEC / service-level research, 2026-12-09).
 *
 * Guarantees (SPEC sections 3 and 5):
 * - a file whose entry UUID is already processed is skipped, never
 *   double-inserted (the Health Connect clientRecordId is the second
 *   half of the same guarantee);
 * - a file that fails validation is left in the inbox, reported once,
 *   and recorded in the diagnostics log — it never blocks other files;
 * - one pass imports at most [MAX_FILES_PER_SYNC] files and reads at
 *   most [MAX_FILE_BYTES] per file.
 *
 * Moving a file inside a tree is provider-dependent. The strategy, in
 * order (see moveToProcessed):
 * 1. DocumentsContract.moveDocument — a true move, when the provider
 *    supports it (local storage does).
 * 2. Copy the bytes into processed/ and delete the original.
 * 3. If even the delete is refused (the Drive DocumentsProvider is the
 *    expected case: it historically supports neither move nor delete
 *    through SAF), record the file's document id in [ImportStore] and
 *    leave the file in the inbox; later passes skip it by document id
 *    before reading it, so it is never imported twice.
 */
class SafImporter(
    private val context: Context,
    private val store: ImportStore,
    private val writer: HealthConnectWriter,
) {
    private data class Structure(val root: DocumentFile, val inbox: DocumentFile, val processed: DocumentFile)

    /**
     * Setup-time check used right after the user picks the folder:
     * verifies the tree is usable, creates inbox/ + processed/ when
     * absent, and drops the bundled FORMAT.md into the root when absent
     * (best effort) so an AI opening the folder can recover the format
     * from the environment (SPEC section 8).
     */
    fun prepare(folderUri: Uri) {
        val structure = ensureStructure(folderUri)
        dropFormatSpec(structure.root)
    }

    /** One full pass: ensure structure, import new inbox files, move them. */
    suspend fun sync(folderUri: Uri): SafSyncResult {
        val structure = ensureStructure(folderUri)
        val core = EntryImporter(store, writer)
        val imported = mutableListOf<ImportLogEntry>()
        val rejected = mutableListOf<String>()
        val moveFailures = mutableListOf<String>()
        var skipped = 0

        val files =
            structure.inbox
                .listFiles()
                .filter { it.isFile && it.name?.endsWith(".json", ignoreCase = true) == true }
                .sortedBy { it.name }
                .take(MAX_FILES_PER_SYNC)

        for (file in files) {
            val displayName = file.name ?: "unnamed.json"
            val docId = documentIdOf(file)
            // Files that imported on an earlier pass but could not be
            // moved out of the inbox: skip by document id, before any
            // read, so they cost nothing and can never double-import.
            if (docId != null && store.isDocImported(docId)) {
                skipped++
                continue
            }
            val outcome =
                try {
                    core.importText(readText(file))
                } catch (e: Exception) {
                    EntryOutcome.Rejected(e.message ?: e.javaClass.simpleName)
                }
            when (outcome) {
                is EntryOutcome.Imported -> {
                    imported.add(outcome.logEntry)
                    moveToProcessed(file, structure, displayName, moveFailures)
                }
                EntryOutcome.SkippedAlreadyProcessed -> {
                    skipped++
                    // The record is already in Health Connect; still
                    // drain the file so the inbox reflects reality.
                    moveToProcessed(file, structure, displayName, moveFailures)
                }
                is EntryOutcome.Rejected -> {
                    // Left in place so it can be fixed in place.
                    // Reported once (keyed by document id, falling back
                    // to the display name) and written to the
                    // diagnostics log on that first report.
                    val key = docId ?: displayName
                    if (key !in store.notifiedRejectedIds()) {
                        store.markRejectedNotified(key)
                        store.addDiagnostic(
                            DIAG_VALIDATION_FAILED,
                            "$displayName: ${outcome.reason}",
                        )
                        rejected.add("$displayName: ${outcome.reason}")
                    }
                }
            }
        }
        return SafSyncResult(imported, skipped, rejected, moveFailures)
    }

    /**
     * Resolves the picked tree and finds or creates the inbox/ and
     * processed/ subfolders. Throws IllegalStateException when the tree
     * is gone or the provider refuses the creation — callers surface
     * that as a setup problem, never as a silent no-op.
     */
    private fun ensureStructure(folderUri: Uri): Structure {
        val root =
            DocumentFile.fromTreeUri(context, folderUri)
                ?: throw IllegalStateException("folder is no longer accessible")
        if (!root.exists() || !root.isDirectory) {
            throw IllegalStateException("folder is no longer accessible")
        }
        val inbox = findOrCreateDir(root, INBOX_FOLDER_NAME)
        val processed = findOrCreateDir(root, PROCESSED_FOLDER_NAME)
        return Structure(root, inbox, processed)
    }

    private fun findOrCreateDir(parent: DocumentFile, name: String): DocumentFile {
        parent.findFile(name)?.let { if (it.isDirectory) return it }
        return parent.createDirectory(name)
            ?: throw IllegalStateException("cannot create the $name folder")
    }

    /** Best-effort: places the bundled FORMAT.md in the root if absent. */
    private fun dropFormatSpec(root: DocumentFile) {
        try {
            if (root.findFile(FORMAT_FILE_NAME) != null) return
            val created = root.createFile("text/markdown", FORMAT_FILE_NAME) ?: return
            val text =
                context.assets.open(FORMAT_FILE_NAME).bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            context.contentResolver.openOutputStream(created.uri)?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            // A convenience for the AI side, not a requirement for
            // imports: never fail setup over it.
        }
    }

    /**
     * Moves [file] from inbox/ to processed/, degrading gracefully
     * through the strategies in the class doc. Any strategy that leaves
     * the original behind records its document id so later passes skip
     * it, and reports the file once via [moveFailures].
     */
    private fun moveToProcessed(
        file: DocumentFile,
        structure: Structure,
        displayName: String,
        moveFailures: MutableList<String>,
    ) {
        val resolver = context.contentResolver
        val srcDocId = documentIdOf(file)

        // 1) A true move, when the provider supports it.
        // (moveDocument takes document URIs, not document ids.)
        try {
            DocumentsContract.moveDocument(
                resolver,
                file.uri,
                structure.inbox.uri,
                structure.processed.uri,
            )
            return
        } catch (e: Exception) {
            // Unsupported by this provider — fall through to copy.
        }

        // 2) Copy the bytes into processed/, then delete the original.
        val copied =
            try {
                copyInto(file, structure.processed)
            } catch (e: Exception) {
                null
            }
        if (copied != null) {
            val deleted =
                try {
                    DocumentsContract.deleteDocument(resolver, file.uri)
                } catch (e: Exception) {
                    false
                }
            if (deleted) return
            // The copy is in processed/ but the original could not be
            // removed: dedupe by document id from here on.
            if (srcDocId != null) store.markDocImported(srcDocId)
            moveFailures.add(displayName)
            return
        }

        // 3) Nothing could be moved: remember the document id so the
        // file is skipped (never re-imported) on later passes.
        if (srcDocId != null) store.markDocImported(srcDocId)
        moveFailures.add(displayName)
    }

    /** Copies [file]'s bytes into [targetDir] under the same name. */
    private fun copyInto(file: DocumentFile, targetDir: DocumentFile): Uri? {
        val name = file.name ?: return null
        val mime = file.type ?: "application/json"
        val created =
            DocumentsContract.createDocument(context.contentResolver, targetDir.uri, mime, name)
                ?: return null
        val input =
            context.contentResolver.openInputStream(file.uri)
                ?: throw IllegalStateException("cannot open file")
        input.use { src ->
            context.contentResolver.openOutputStream(created)?.use { out ->
                src.copyTo(out)
            } ?: throw IllegalStateException("cannot write copied file")
        }
        return created
    }

    private fun documentIdOf(file: DocumentFile): String? =
        try {
            DocumentsContract.getDocumentId(file.uri)
        } catch (e: Exception) {
            null
        }

    private fun readText(file: DocumentFile): String {
        val stream =
            context.contentResolver.openInputStream(file.uri)
                ?: throw IllegalStateException("cannot open file")
        stream.use {
            // Read at most one byte past the cap so an oversized file is
            // rejected without ever being fully loaded into memory.
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val want = MAX_FILE_BYTES + 1 - total
                if (want <= 0) break
                val read = it.read(chunk, 0, minOf(chunk.size, want))
                if (read < 0) break
                buffer.write(chunk, 0, read)
                total += read
                if (total > MAX_FILE_BYTES) break
            }
            require(total <= MAX_FILE_BYTES) { "file too large" }
            return String(buffer.toByteArray(), Charsets.UTF_8)
        }
    }

    private companion object {
        const val INBOX_FOLDER_NAME = "inbox"
        const val PROCESSED_FOLDER_NAME = "processed"
        const val FORMAT_FILE_NAME = "FORMAT.md"
        const val MAX_FILES_PER_SYNC = 50
        const val MAX_FILE_BYTES = 64 * 1024
    }
}
