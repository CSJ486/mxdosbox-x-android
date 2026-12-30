package com.example

import com.example.data.config.ConfigIssue
import com.example.data.config.DosBoxConfig
import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DosBoxConfigParserTest {

    @Test
    fun `preserves unknown keys comments and autoexec lines on round trip`() {
        val raw = """
            # Header comment
            [dosbox]
            machine=svga_s3
            memsize=32
            custom_future_key=hello_world

            [unknown_section]
            foo=bar

            [autoexec]
            echo READY
        """.trimIndent()

        val cfg = DosBoxConfig.parse(raw)
        assertEquals("svga_s3", cfg.get("dosbox", "machine"))
        assertEquals("hello_world", cfg.get("dosbox", "custom_future_key"))
        assertEquals("bar", cfg.get("unknown_section", "foo"))
        assertTrue(cfg.countUnknownKeys() >= 2)

        cfg.set("dosbox", "memsize", "64")
        val serialized = cfg.serialize()
        assertTrue(serialized.contains("# Header comment"))
        assertTrue(serialized.contains("memsize=64"))
        assertTrue(serialized.contains("custom_future_key=hello_world"))
        assertTrue(serialized.contains("[unknown_section]"))
        assertTrue(serialized.contains("foo=bar"))
        assertTrue(serialized.contains("echo READY"))
    }

    @Test
    fun `validation flags invalid memory direct3d output and bad cycles`() {
        val cfg = DosBoxConfig.parse(
            """
            [sdl]
            output=direct3d
            [dosbox]
            memsize=9999
            [cpu]
            cycles=turbo_invalid
            """.trimIndent()
        )
        val errors = cfg.validate().filter { it.severity == ConfigIssue.Severity.ERROR }
        assertTrue(errors.any { it.key == "output" })
        assertTrue(errors.any { it.key == "memsize" })
        assertTrue(errors.any { it.key == "cycles" })
    }

    @Test
    fun `default config builds autoexec mount lines for mounted drives`() {
        val profile = DosProfileEntity(id = 1, name = "Test", machine = "vgaonly", memoryMb = 8)
        val drives = listOf(
            DriveMappingEntity(
                profileId = 1,
                driveLetter = "C",
                mediaType = DriveMediaType.FOLDER.name,
                sourceUri = "content://tree/abc",
                stagedPath = "/data/user/0/app/files/dos_storage",
                displayName = "dos",
                isMounted = true
            )
        )
        val cfg = DosBoxConfig.createDefault(profile, drives)
        val text = cfg.serialize()
        assertTrue(text.contains("machine=vgaonly"))
        assertTrue(text.contains("securemode=true"))
        assertTrue(text.contains("mount C \"/data/user/0/app/files/dos_storage\""))
    }
}
