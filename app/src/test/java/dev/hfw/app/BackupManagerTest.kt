package dev.hfw.app

import dev.hfw.state.Op
import dev.hfw.state.StateData
import dev.hfw.state.neutralState
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManagerTest {
    private fun <T> withDirs(n: Int, block: (List<File>) -> T): T {
        val dirs = List(n) { Files.createTempDirectory("hfw-t").toFile() }
        try { return block(dirs) } finally { dirs.forEach { it.deleteRecursively() } }
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) { zos.putNextEntry(ZipEntry(name)); zos.write(bytes); zos.closeEntry() }
        }
        return out.toByteArray()
    }

    @Test fun exportAndImportRoundTrip() = withDirs(2) { (srcDir, dstDir) ->
        val src = RuleStore(srcDir)
        val png = byteArrayOf(1, 2, 3, 4)
        assertTrue(src.apply(listOf(
            Op.Hide(10, "com.hidden", true),
            Op.Name("com.app", "Custom", user = 10),
            Op.Icon("com.app", 42L, user = 10),
        ), "10:com.app" to png))

        val zipOut = ByteArrayOutputStream()
        assertTrue(BackupManager.exportZip(src, zipOut).ok)

        val dst = RuleStore(dstDir)
        val result = BackupManager.importZip(dst, ByteArrayInputStream(zipOut.toByteArray())) { true }
        assertTrue(result.ok)
        assertEquals(0, result.droppedIcons)
        assertEquals(src.hash(), dst.hash())
        assertEquals("Custom", dst.state.labelOf("com.app", 10))
        assertArrayEquals(png, dst.iconBytes("com.app", 10)?.first)
    }

    @Test fun exportWritesAManifest() = withDirs(1) { (dir) ->
        val src = RuleStore(dir)
        assertTrue(src.apply(listOf(Op.Hide(0, "com.x", true))))
        val out = ByteArrayOutputStream()
        assertTrue(BackupManager.exportZip(src, out, appVersion = "9.9", now = 1234L).ok)
        var manifest: JSONObject? = null
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (e.name == "manifest.json") manifest = JSONObject(zis.readBytes().toString(Charsets.UTF_8))
            }
        }
        assertNotNull(manifest)
        assertEquals("9.9", manifest!!.getString("app"))
        assertEquals(1234L, manifest!!.getLong("created"))
        assertEquals(1, manifest!!.getInt("schema"))
    }

    @Test fun rejectsZipSlipAndMissingRules() = withDirs(1) { (dir) ->
        val store = RuleStore(dir)
        val slip = BackupManager.importZip(store, ByteArrayInputStream(zipOf("../evil.txt" to "nope".toByteArray()))) { true }
        assertEquals(ImportFailure.NOT_A_BACKUP, slip.failure)

        val noRules = BackupManager.importZip(store, ByteArrayInputStream(zipOf("icons/0_com.app.png" to byteArrayOf(1, 2)))) { true }
        assertEquals(ImportFailure.NOT_A_BACKUP, noRules.failure)
    }

    @Test fun anIconThatIsMissingOrUnreadableIsReportedNotHidden() = withDirs(2) { (srcDir, dstDir) ->
        val src = RuleStore(srcDir)
        assertTrue(src.apply(listOf(Op.Name("com.keep", "Keep"), Op.Icon("com.keep", 5L)), "com.keep" to byteArrayOf(1, 2, 3)))
        assertTrue(src.apply(listOf(Op.Name("com.bad", "Bad"), Op.Icon("com.bad", 6L)), "com.bad" to byteArrayOf(9, 9, 9)))
        val out = ByteArrayOutputStream()
        assertTrue(BackupManager.exportZip(src, out).ok)

        val dst = RuleStore(dstDir)
        // the second icon fails validation on import
        val result = BackupManager.importZip(dst, ByteArrayInputStream(out.toByteArray())) { it[0] == 1.toByte() }
        assertTrue(result.ok)
        assertEquals(1, result.droppedIcons)
        assertEquals("Bad", dst.state.apps["com.bad"]?.label) // the name survives
        assertEquals(0L, dst.state.apps["com.bad"]?.iconRev)
        assertNotNull(dst.iconBytes("com.keep"))
        assertNull(dst.iconBytes("com.bad"))
    }

    @Test fun aBackupFromANewerSchemaSaysSo() = withDirs(1) { (dir) ->
        val store = RuleStore(dir)
        val newer = JSONObject().put("schema", 99).put("autoHide", true).toString().toByteArray()
        val result = BackupManager.importZip(store, ByteArrayInputStream(zipOf("rules.json" to newer))) { true }
        assertEquals(ImportFailure.NEWER_VERSION, result.failure)
    }

    @Test fun garbageRulesIsJustNotABackup() = withDirs(1) { (dir) ->
        val store = RuleStore(dir)
        val result = BackupManager.importZip(store, ByteArrayInputStream(zipOf("rules.json" to "not json".toByteArray()))) { true }
        assertEquals(ImportFailure.NOT_A_BACKUP, result.failure)
    }

    @Test fun anOversizedActiveIconFailsTheExportInsteadOfBeingDropped() = withDirs(1) { (dir) ->
        val src = RuleStore(dir)
        assertTrue(src.apply(listOf(Op.Name("com.big", "Big"), Op.Icon("com.big", 5L)), "com.big" to byteArrayOf(1, 2, 3)))
        // grow the stored icon past the limit behind the store's back
        File(File(dir, "icons"), "com.big.png").writeBytes(ByteArray(dev.hfw.state.Limits.MAX_ICON_BYTES + 1))
        val result = BackupManager.exportZip(src, ByteArrayOutputStream())
        assertEquals(ExportFailure.ICON_TOO_LARGE, result.failure)
    }

    @Test fun wipeLocalLeavesTheSameNeutralStateAsTheHook() = withDirs(1) { (dir) ->
        val store = RuleStore(dir)
        assertTrue(store.apply(listOf(Op.Hide(0, "com.h", true), Op.Name("com.n", "N"), Op.Icon("com.n", 3L)), "com.n" to byteArrayOf(1, 2, 3)))
        assertTrue(store.pendingCount > 0)
        assertTrue(store.wipeLocal())
        assertEquals(0, store.pendingCount)
        assertEquals(neutralState(), store.state)
        assertEquals(dev.hfw.state.Canonical.hash(neutralState()), store.hash())
        assertTrue(File(dir, "icons").listFiles().orEmpty().isEmpty())
        // a fresh start from disk sees the neutral state too, not the old rules
        assertEquals(neutralState(), RuleStore(dir).state)
        assertFalse(neutralState() == StateData())
    }
}
