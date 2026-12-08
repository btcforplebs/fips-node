package com.havenapp.fipsnode

import android.content.Context
import com.havenapp.fipsnode.config.ConfigStore
import com.havenapp.fipsnode.key.KeystoreWrapper
import com.havenapp.fipsnode.key.LegacyKeyMigration
import com.havenapp.fipsnode.key.NodeKeyStore
import java.io.File

/** Where the app keeps its files. The service and the screens share these. */
object AppFiles {
    /** The node key: Keystore-wrapped, in no-backup storage, so it stays on this device. */
    fun keyStore(context: Context) =
        NodeKeyStore(File(context.noBackupFilesDir, "node-key.bin"), KeystoreWrapper())

    fun configStore(context: Context) = ConfigStore(File(context.filesDir, "node.yaml"))

    /** Moves A1's plain-text key (filesDir/mesh/nsec) into [keyStore], once. */
    fun migrateLegacyKey(context: Context) =
        LegacyKeyMigration.run(File(context.filesDir, "mesh/nsec"), keyStore(context))
}
