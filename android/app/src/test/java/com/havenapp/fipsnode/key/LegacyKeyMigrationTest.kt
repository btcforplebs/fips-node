package com.havenapp.fipsnode.key

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LegacyKeyMigrationTest {
    @get:Rule val dir = TemporaryFolder()

    private fun legacy() = File(dir.root, "mesh/nsec")
    private fun store(w: FakeWrapper = FakeWrapper()) = NodeKeyStore(File(dir.root, "node-key.bin"), w)
    private fun writeLegacy(k: NodeKey) { legacy().parentFile!!.mkdirs(); legacy().writeText(k.nsec + "\n") }

    @Test fun movesThePlainKeyAndKeepsItsIdentity() {
        val k = NodeKey.generate()
        writeLegacy(k)
        val s = store()
        assertEquals(LegacyKeyMigration.Result.MOVED, LegacyKeyMigration.run(legacy(), s))
        assertEquals(k, s.load())
        assertFalse("plain key left behind", legacy().exists())
        assertFalse(File(dir.root, "node-key.bin").readText(Charsets.ISO_8859_1).contains("nsec1"))
        assertEquals(LegacyKeyMigration.Result.NOTHING_TO_DO, LegacyKeyMigration.run(legacy(), s))
    }

    @Test fun sameKeyAlreadySavedJustWipesThePlainFile() {
        val k = NodeKey.generate()
        val s = store().also { it.save(k) }
        writeLegacy(k)
        assertEquals(LegacyKeyMigration.Result.ALREADY_MOVED, LegacyKeyMigration.run(legacy(), s))
        assertFalse(legacy().exists())
    }

    @Test fun aDifferentSavedKeyKeepsBoth() {
        val s = store().also { it.save(NodeKey.generate()) }
        val old = NodeKey.generate()
        writeLegacy(old)
        assertEquals(LegacyKeyMigration.Result.KEPT_BOTH, LegacyKeyMigration.run(legacy(), s))
        assertTrue(legacy().exists())
        assertEquals(old, NodeKey.fromNsec(legacy().readText()))
    }

    @Test fun aDamagedPlainFileIsReportedAndLeftAlone() {
        legacy().parentFile!!.mkdirs(); legacy().writeText("garbage")
        try { LegacyKeyMigration.run(legacy(), store()); fail() } catch (_: NodeKeyStoreException) {}
        assertEquals("garbage", legacy().readText())
        assertFalse(File(dir.root, "node-key.bin").exists())
    }

    @Test fun aKeystoreFailureKeepsThePlainFile() {
        val k = NodeKey.generate()
        writeLegacy(k)
        try { LegacyKeyMigration.run(legacy(), store(FakeWrapper().apply { broken = true })); fail() } catch (_: NodeKeyStoreException) {}
        assertTrue(legacy().exists())
    }
}
