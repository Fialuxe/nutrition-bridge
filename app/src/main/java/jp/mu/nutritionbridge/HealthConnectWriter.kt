package jp.mu.nutritionbridge

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.NutritionRecord

/**
 * The only code that talks to Health Connect.
 *
 * Requests exactly one permission — Nutrition write (SPEC section 5) —
 * and inserts or deletes single [NutritionRecord]s. Undo deletes by the
 * record id returned at insert time, with the entry UUID as the
 * clientRecordId fallback.
 *
 * v0.3: the SDK status is exposed instead of collapsing everything into
 * "not available", because on the target device the step-1 failure was
 * undiagnosable — the app could not say whether Health Connect was
 * missing, outdated, or simply unpermitted. Callers are expected to check
 * [hasWritePermission] before [insert]; [insert] itself also fails with
 * a descriptive error rather than a bare SecurityException from deep in
 * the client when the permission is missing.
 */
class HealthConnectWriter(context: Context) {

    /** Health Connect readiness on this device, in plain terms. */
    enum class SdkStatus {
        /** Ready to use. */
        AVAILABLE,

        /** No Health Connect provider on this device. */
        UNAVAILABLE,

        /** A provider exists but is too old; it must be updated first. */
        UPDATE_REQUIRED,
    }

    val sdkStatus: SdkStatus =
        when (HealthConnectClient.getSdkStatus(context)) {
            HealthConnectClient.SDK_AVAILABLE -> SdkStatus.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
                SdkStatus.UPDATE_REQUIRED
            else -> SdkStatus.UNAVAILABLE
        }

    private val client: HealthConnectClient? =
        if (sdkStatus == SdkStatus.AVAILABLE) {
            HealthConnectClient.getOrCreate(context)
        } else {
            null
        }

    val isAvailable: Boolean
        get() = client != null

    /** True only when Nutrition write is actually in the granted set. */
    suspend fun hasWritePermission(): Boolean {
        val hc = client ?: return false
        return hc.permissionController.getGrantedPermissions().contains(REQUIRED_PERMISSION)
    }

    /**
     * Inserts the record and returns the Health Connect record id.
     *
     * @throws IllegalStateException when Health Connect is unavailable or
     * the write permission is not granted — with the SDK status named,
     * so the import history can show exactly which precondition failed.
     * Any exception the client itself raises propagates unchanged; the
     * caller records its class and message into the diagnostics log.
     */
    suspend fun insert(entry: MealEntry): String {
        val hc =
            client
                ?: throw IllegalStateException(
                    "Health Connect is not available (sdkStatus=$sdkStatus)"
                )
        check(hasWritePermission()) {
            "Health Connect write permission is not granted (WRITE_NUTRITION)"
        }
        val response = hc.insertRecords(listOf(entry.toRecord()))
        return response.recordIdsList.first()
    }

    /** Deletes one record by id; used by the history list's undo. */
    suspend fun delete(recordId: String) {
        delete(recordId, null)
    }

    /**
     * Deletes one record by its Health Connect id, falling back to the
     * entry UUID as clientRecordId when the id lookup fails (the record
     * was written with that clientRecordId, see MealEntry.toRecord).
     */
    suspend fun delete(recordId: String, entryId: String?) {
        val hc = client ?: error("Health Connect is not available")
        try {
            hc.deleteRecords(
                recordType = NutritionRecord::class,
                recordIdsList = listOf(recordId),
                clientRecordIdsList = emptyList(),
            )
        } catch (e: Exception) {
            if (entryId == null) throw e
            hc.deleteRecords(
                recordType = NutritionRecord::class,
                recordIdsList = emptyList(),
                clientRecordIdsList = listOf(entryId),
            )
        }
    }

    companion object {
        val REQUIRED_PERMISSIONS: Set<String> =
            setOf(HealthPermission.getWritePermission(NutritionRecord::class))
        private val REQUIRED_PERMISSION: String =
            HealthPermission.getWritePermission(NutritionRecord::class)
    }
}
