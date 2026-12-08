package com.havenapp.fipsnode

import android.content.Context
import com.havenapp.fipsnode.config.ConfigStore
import com.havenapp.fipsnode.key.KeystoreWrapper
import com.havenapp.fipsnode.key.LegacyKeyMigration
import com.havenapp.fipsnode.key.NodeKeyStore
import java.io.File

/**
 * Where the app keeps its files. The service and the screens share ONE
 * [NodeKeyStore] per process, so its locking covers both (two instances
 * could each mint a first key).
 *
 * The A1 plain-text key is moved before anything can read the store: a
 * screen that loaded first would otherwise make a fresh key and leave the
 * old identity behind (Tron, keys review of de016c1).
 */
object AppFiles {
    private var store: NodeKeyStore? = null

    /** What moving A1's key did, once per process; null until [keyStore] runs. */
    @Volatile var migration: LegacyKeyMigration.Result? = null
        private set

    /** Why A1's key could not be moved (a damaged file, a Keystore failure); the node must not start. */
    @Volatile var migrationProblem: String? = null
        private set

    fun legacyKeyFile(context: Context) = File(context.filesDir, "mesh/nsec")

    /** The node key: Keystore-wrapped, in no-backup storage. A1's key is moved in first. */
    @Synchronized
    fun keyStore(context: Context): NodeKeyStore {
        store?.let { return it }
        val s = NodeKeyStore(File(context.applicationContext.noBackupFilesDir, "node-key.bin"), KeystoreWrapper())
        try {
            migration = LegacyKeyMigration.run(legacyKeyFile(context), s)
        } catch (e: Exception) {
            migrationProblem = e.message ?: e.toString()
        }
        store = s
        return s
    }

    /** The user settled two keys (KEPT_BOTH) one way or the other. */
    @Synchronized
    fun migrationSettled() {
        migration = LegacyKeyMigration.Result.NOTHING_TO_DO
    }

    fun configStore(context: Context) = ConfigStore(File(context.filesDir, "node.yaml"))
}
