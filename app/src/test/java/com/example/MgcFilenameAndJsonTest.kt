package com.example

import com.example.data.mgc.MgcFilenameUtil
import com.example.data.mgc.StrictJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MgcFilenameAndJsonTest {

    @Test
    fun `default export filenames follow exact profile-name_mxdosboxx mgc rule`() {
        assertEquals("Default_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename("Default"))
        assertEquals("DOS_Games_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename("DOS Games"))
        assertEquals(
            "Windows_3_1_Test_mxdosboxx.mgc",
            MgcFilenameUtil.defaultExportFilename("Windows 3.1 Test")
        )
        assertEquals(
            "My_Retro_Computer_mxdosboxx.mgc",
            MgcFilenameUtil.defaultExportFilename("My Retro Computer")
        )
    }

    @Test
    fun `filename normalization sanitizes unsafe characters whitespace dots and empty fallback`() {
        assertEquals("Imported_Profile_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename(""))
        assertEquals("Imported_Profile_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename("   ...   "))
        assertEquals("Imported_Profile_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename(".."))
        assertEquals(
            "My_Game_v2_mxdosboxx.mgc",
            MgcFilenameUtil.defaultExportFilename("  My/Game\\:v2*?\"<>|...  ")
        )
        // Suffix appears once even if user named profile ending with _mxdosboxx
        assertEquals(
            "Retro_PC_mxdosboxx.mgc",
            MgcFilenameUtil.defaultExportFilename("Retro_PC_mxdosboxx")
        )
    }

    @Test
    fun `filename truncation preserves Unicode and never splits surrogate pairs`() {
        val emoji = "\uD83D\uDCBE" // floppy disk surrogate pair (2 UTF-16 code units)
        val longName = "A".repeat(63) + emoji + "Extra"
        val filename = MgcFilenameUtil.defaultExportFilename(longName)
        assertTrue(filename.endsWith("_mxdosboxx.mgc"))
        val stem = filename.removeSuffix("_mxdosboxx.mgc")
        assertTrue(stem.length <= 64)
        assertFalse(Character.isHighSurrogate(stem.last()))
        // Verify valid Unicode letters are preserved
        assertEquals("Café_DOS_mxdosboxx.mgc", MgcFilenameUtil.defaultExportFilename("Café DOS"))
    }

    @Test
    fun `archive entry path validator rejects traversal absolute windows drive and unexpected entries`() {
        assertTrue(MgcFilenameUtil.validateArchiveEntryPath("manifest.json").isSuccess)
        assertTrue(MgcFilenameUtil.validateArchiveEntryPath("profile.json").isSuccess)
        assertTrue(MgcFilenameUtil.validateArchiveEntryPath("dosbox-x.conf").isSuccess)
        assertTrue(MgcFilenameUtil.validateArchiveEntryPath("assets/disk_0001.img").isSuccess)

        val badPaths = listOf(
            "",
            "/manifest.json",
            "../profile.json",
            "assets/../../evil.img",
            "assets/./disk.img",
            "assets\\disk.img",
            "C:\\dosbox.conf",
            "C:dosbox.conf",
            "assets/",
            "assets/nested/disk.img",
            "unexpected.txt",
            "assets/bad\u0000name.img"
        )
        for (bad in badPaths) {
            assertTrue("Expected failure for '$bad'", MgcFilenameUtil.validateArchiveEntryPath(bad).isFailure)
        }
    }

    @Test
    fun `strict json rejects duplicate keys malformed json and trailing garbage`() {
        val valid = StrictJson.parseObject("""{"a": 1, "b": {"c": "ok"}}""")
        assertEquals(1, valid.intOrNull("a"))

        val duplicateRoot = runCatching {
            StrictJson.parseObject("""{"a": 1, "a": 2}""")
        }
        assertTrue(duplicateRoot.isFailure)

        val duplicateNested = runCatching {
            StrictJson.parseObject("""{"outer": {"k": "one", "k": "two"}}""")
        }
        assertTrue(duplicateNested.isFailure)

        val trailing = runCatching {
            StrictJson.parseObject("""{"a": 1} extra""")
        }
        assertTrue(trailing.isFailure)

        val controlChar = runCatching {
            StrictJson.parseObject("{\"a\": \"line1\nline2\"}")
        }
        assertTrue(controlChar.isFailure)
    }
}
