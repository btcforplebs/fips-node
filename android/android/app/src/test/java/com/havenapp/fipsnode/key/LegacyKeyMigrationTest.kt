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

    @Test fun aLeftoverTmpCopyIsWiped() {
        val k = NodeKey.generate()
        writeLegacy(k)
        val tmp = File(dir.root, "mesh/nsec.tmp").apply { writeText(k.nsec) }
        LegacyKeyMigration.run(legacy(), store())
        assertFalse("plain tmp copy left behind", tmp.exists())
    }

    @Test fun migratingBeforeTheFirstLoadKeepsTheA1Identity() {
        // AppFiles.keyStore() runs the migration before anything can load or mint.
        val k = NodeKey.generate()
        writeLegacy(k)
        val s = store()
        LegacyKeyMigration.run(legacy(), s)
        assertEquals(k, s.loadOrGenerate())
    }

    @Test fun loadingFirstWouldHaveMintedASecondKey() {
        // The order Tron flagged: a load before the migration mints a new key.
        val k = NodeKey.generate()
        writeLegacy(k)
        val s = store()
        s.loadOrGenerate()
        assertEquals(LegacyKeyMigration.Result.KEPT_BOTH, LegacyKeyMigration.run(legacy(), s))
    }

    @Test fun useOldReplacesTheSavedKeyAndWipesThePlainFile() {
        val s = store().also { it.save(NodeKey.generate()) }
        val old = NodeKey.generate()
        writeLegacy(old)
        LegacyKeyMigration.run(legacy(), s)
        assertEquals(old, LegacyKeyMigration.oldKey(legacy()))
        LegacyKeyMigration.useOld(legacy(), s)
        assertEquals(old, s.load())
        assertFalse(legacy().exists())
    }

    @Test fun dropOldKeepsTheSavedKey() {
        val cur = NodeKey.generate()
        val s = store().also { it.save(cur) }
        writeLegacy(NodeKey.generate())
        LegacyKeyMigration.run(legacy(), s)
        LegacyKeyMigration.dropOld(legacy())
        assertEquals(cur, s.load())
        assertFalse(legacy().exists())
    }

    @Test fun useOldOnABrokenStoreKeepsThePlainFile() {
        val w = FakeWrapper()
        val s = store(w).also { it.save(NodeKey.generate()) }
        writeLegacy(NodeKey.generate())
        w.broken = true
        try { LegacyKeyMigration.useOld(legacy(), s); fail() } catch (_: NodeKeyStoreException) {}
        assertTrue(legacy().exists())
    }
}
