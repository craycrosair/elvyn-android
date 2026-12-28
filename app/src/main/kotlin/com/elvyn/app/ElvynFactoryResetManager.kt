package com.elvyn.app

import android.content.Context
import android.content.Intent
import com.elvyn.core.database.ElvynDatabaseHelper
import com.elvyn.core.database.ElvynDatabaseRepository
import com.elvyn.core.database.ElvynSchema
import com.elvyn.core.inference.InferenceCoordinator
import com.elvyn.core.models.ModelStorageManager
import com.elvyn.core.security.KeystoreKeyManager
import java.io.File

data class FactoryResetStepResult(
    val step: String,
    val succeeded: Boolean,
    val detail: String,
)

data class FactoryResetReport(
    val completedAtMs: Long,
    val steps: List<FactoryResetStepResult>,
    val remainingOwnedPaths: List<String>,
    val revokedUriCount: Int,
    val keyDestroyed: Boolean,
) {
    val allClean: Boolean get() = steps.all { it.succeeded } && remainingOwnedPaths.isEmpty() && keyDestroyed
}

/**
 * Executes an irreversible, application-owned Factory Reset / Wipe All Data flow.
 *
 * Scope guarantees:
 * - Only targets storage roots, database files, preferences, persisted SAF grants, and Keystore
 *   aliases strictly owned by ELVYN.
 * - Never deletes user-owned original documents or external GGUF files outside ELVYN-owned directories.
 * - Reports partial failures honestly so the user can retry or uninstall via Android Settings.
 * - Does NOT claim forensic zero-trace flash erasure (NAND wear-leveling / OS logs remain outside app control).
 */
class ElvynFactoryResetManager(
    private val context: Context,
) {
    suspend fun executeReset(
        inferenceCoordinator: InferenceCoordinator,
        repository: ElvynDatabaseRepository?,
        modelStorage: ModelStorageManager,
        cancelTransfers: suspend () -> Boolean,
        cancelGeneration: suspend () -> Unit,
        stopOwnedServices: () -> Unit,
    ): FactoryResetReport {
        val steps = mutableListOf<FactoryResetStepResult>()
        val remaining = mutableListOf<String>()

        // 1. Cancel active generation and downloads
        try {
            cancelGeneration()
            // A transfer that still runs would write its file again after the storage was wiped (AUD-015).
            val stopped = cancelTransfers()
            steps += FactoryResetStepResult(
                "Cancel active generation & downloads",
                stopped,
                if (stopped) "Generation and transfers stopped." else "A transfer did not stop in time and may leave a file behind.",
            )
        } catch (e: Exception) {
            steps += FactoryResetStepResult("Cancel active generation & downloads", false, e.message ?: "Failed")
        }

        // 2. Unload native model and verify handle release
        val unloaded = try {
            inferenceCoordinator.unloadModel("Factory reset wipe.")
        } catch (e: Exception) {
            false
        }
        steps += FactoryResetStepResult(
            "Unload native model",
            unloaded,
            if (unloaded) "Native model handle verified released." else "Failed to confirm native model release.",
        )

        // 3. Stop any owned background services (none currently persistent; hook kept explicit)
        try {
            stopOwnedServices()
            steps += FactoryResetStepResult("Stop owned services", true, "No owned services left running.")
        } catch (e: Exception) {
            steps += FactoryResetStepResult("Stop owned services", false, e.message ?: "Failed")
        }

        // 4. Close encrypted SQLCipher database
        try {
            repository?.closeDatabase()
            steps += FactoryResetStepResult("Close SQLCipher database", true, "Database closed and key buffer zeroed.")
        } catch (e: Exception) {
            steps += FactoryResetStepResult("Close SQLCipher database", false, e.message ?: "Failed")
        }

        // 5. Delete database & WAL/SHM/journal sidecars
        val dbRemaining = ElvynDatabaseHelper.deleteDatabaseAndSidecars(context, ElvynSchema.DATABASE_NAME)
        remaining += dbRemaining
        steps += FactoryResetStepResult(
            "Remove database & WAL/SHM files",
            dbRemaining.isEmpty(),
            if (dbRemaining.isEmpty()) "Encrypted database and sidecars deleted." else "${dbRemaining.size} file(s) remained.",
        )

        // 6. Wipe ELVYN-owned storage layout (models, downloads, quarantine, docs, memory, logs, temp, backups, cache)
        val wipeReport = modelStorage.wipeAllOwnedStorage()
        remaining += wipeReport.remainingPaths
        steps += FactoryResetStepResult(
            "Remove the app's own models, docs & caches",
            wipeReport.clean,
            if (wipeReport.clean) "Deleted ${wipeReport.deletedFileCount} file(s)/folder(s)." else "${wipeReport.remainingPaths.size} path(s) could not be deleted.",
        )

        // 7. Clear codeCacheDir contents (app-owned)
        val codeCacheRem = wipeChildrenOnly(context.codeCacheDir)
        remaining += codeCacheRem
        steps += FactoryResetStepResult(
            "Clear code cache",
            codeCacheRem.isEmpty(),
            if (codeCacheRem.isEmpty()) "App code cache cleared." else "${codeCacheRem.size} item(s) remained.",
        )

        // 8. Revoke persisted SAF URI permissions owned by ELVYN (external original files untouched!)
        var revoked = 0
        try {
            val cr = context.contentResolver
            val grants = cr.persistedUriPermissions.toList()
            for (perm in grants) {
                var flags = 0
                if (perm.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
                if (perm.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                if (flags != 0) {
                    cr.releasePersistableUriPermission(perm.uri, flags)
                    revoked++
                }
            }
            steps += FactoryResetStepResult(
                "Revoke persisted SAF grants",
                true,
                "Revoked $revoked grant(s); external user files were left untouched.",
            )
        } catch (e: Exception) {
            steps += FactoryResetStepResult("Revoke persisted SAF grants", false, e.message ?: "Failed")
        }

        // 9. Cryptographic erasure: destroy Android Keystore master KEK & wrapped envelope synchronously
        val keyDestroyed = try {
            KeystoreKeyManager(context).destroyDatabaseKey()
        } catch (_: Exception) {
            false
        }
        steps += FactoryResetStepResult(
            "Destroy Keystore database key",
            keyDestroyed,
            if (keyDestroyed) "Keystore alias & wrapped envelope removed synchronously." else "Key destruction could not be confirmed.",
        )

        // 10. Remove any remaining app-owned shared preferences XML files
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val prefsRemaining = wipeChildrenOnly(prefsDir)
        remaining += prefsRemaining
        steps += FactoryResetStepResult(
            "Reset app preferences",
            prefsRemaining.isEmpty(),
            if (prefsRemaining.isEmpty()) "All app preferences cleared." else "${prefsRemaining.size} preference file(s) remained.",
        )

        // 11. Final verification scan of ELVYN root directories
        val verifyRemaining = mutableListOf<String>()
        if (modelStorage.storageLayout.root.exists() && !modelStorage.storageLayout.root.listFiles().isNullOrEmpty()) {
            verifyRemaining += modelStorage.storageLayout.root.absolutePath
        }
        val dbFile = context.getDatabasePath(ElvynSchema.DATABASE_NAME)
        if (dbFile.exists()) verifyRemaining += dbFile.absolutePath
        for (p in verifyRemaining) {
            if (p !in remaining) remaining += p
        }

        return FactoryResetReport(
            completedAtMs = System.currentTimeMillis(),
            steps = steps,
            remainingOwnedPaths = remaining,
            revokedUriCount = revoked,
            keyDestroyed = keyDestroyed,
        )
    }

    private fun wipeChildrenOnly(dir: File?): List<String> {
        if (dir == null || !dir.exists()) return emptyList()
        val remaining = mutableListOf<String>()
        val children = dir.listFiles() ?: return emptyList()
        for (child in children) {
            if (!child.deleteRecursively() && child.exists()) {
                remaining += child.absolutePath
            }
        }
        return remaining
    }
}
