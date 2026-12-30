package com.example.data.config

import com.example.data.db.DosProfileEntity
import com.example.data.db.DriveMappingEntity
import com.example.data.db.DriveMediaType

data class ConfigIssue(
    val severity: Severity,
    val section: String,
    val key: String,
    val message: String
) {
    enum class Severity { ERROR, WARNING }
}

/**
 * Lossless parser, validator, and serializer for DOSBox-X INI-style configuration files.
 * Preserves comments, section ordering, unknown sections, unknown keys, and [autoexec] lines.
 */
class DosBoxConfig(
    private val sections: LinkedHashMap<String, LinkedHashMap<String, String>> = linkedMapOf(),
    private val comments: LinkedHashMap<String, MutableList<String>> = linkedMapOf(),
    var autoexecLines: MutableList<String> = mutableListOf(),
    private val parseErrors: MutableList<String> = mutableListOf()
) {
    fun get(section: String, key: String, default: String = ""): String {
        val sec = sections[section.lowercase()] ?: return default
        return sec[key.lowercase()] ?: default
    }

    fun set(section: String, key: String, value: String) {
        val secKey = section.lowercase()
        val map = sections.getOrPut(secKey) { linkedMapOf() }
        map[key.lowercase()] = value
    }

    fun hasSection(section: String): Boolean = sections.containsKey(section.lowercase())

    fun sectionNames(): List<String> = sections.keys.toList()

    fun sectionEntries(section: String): Map<String, String> =
        sections[section.lowercase()]?.toMap() ?: emptyMap()

    fun countUnknownKeys(knownMap: Map<String, Set<String>> = KNOWN_KEYS): Int {
        var count = 0
        for ((sec, entries) in sections) {
            val knownForSec = knownMap[sec] ?: emptySet()
            for (k in entries.keys) {
                if (k !in knownForSec) count++
            }
        }
        return count
    }

    fun getParseErrors(): List<String> = parseErrors.toList()

    fun applyProfileMetadata(profile: DosProfileEntity) {
        set("dosbox", "machine", profile.machine)
        set("dosbox", "memsize", profile.memoryMb.toString())
        set("dosbox", "captures", "capture")
        set("dosbox", "securemode", if (profile.secureMode) "true" else "false")
        set("cpu", "core", profile.cpuCore)
        set("cpu", "cputype", profile.cpuType)
        set("cpu", "cycles", profile.cpuCycles)
        set("render", "scaler", profile.scaler)
        set("sblaster", "sbtype", profile.soundDevice)
        set("midi", "mididevice", profile.midiDevice)
        set("dos", "keyboardlayout", profile.keyboardLayout)
    }

    fun serialize(): String {
        val sb = StringBuilder()
        val headerComments = comments["__header__"]
        if (!headerComments.isNullOrEmpty()) {
            headerComments.forEach { sb.appendLine(it) }
            sb.appendLine()
        }

        for ((secName, entries) in sections) {
            if (secName == "autoexec") continue
            sb.append('[').append(secName).appendLine(']')
            comments[secName]?.forEach { sb.appendLine(it) }
            for ((k, v) in entries) {
                sb.append(k).append('=').appendLine(v)
            }
            sb.appendLine()
        }

        sb.appendLine("[autoexec]")
        comments["autoexec"]?.forEach { sb.appendLine(it) }
        for (line in autoexecLines) {
            sb.appendLine(line)
        }
        return sb.toString()
    }

    fun validate(): List<ConfigIssue> {
        val issues = mutableListOf<ConfigIssue>()

        for (err in parseErrors) {
            issues.add(ConfigIssue(ConfigIssue.Severity.ERROR, "syntax", "", err))
        }

        val machine = get("dosbox", "machine", "svga_s3").lowercase()
        if (machine !in SUPPORTED_MACHINES) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "dosbox",
                    "machine",
                    "Unsupported machine type '$machine'."
                )
            )
        }

        val memRaw = get("dosbox", "memsize", "16")
        val memMb = memRaw.toIntOrNull()
        if (memMb == null || memMb !in 1..512) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "dosbox",
                    "memsize",
                    "Memory size '$memRaw' must be an integer between 1 and 512 MB."
                )
            )
        } else if (memMb > 128) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.WARNING,
                    "dosbox",
                    "memsize",
                    "High memory (${memMb}MB) may reduce stability on mobile devices."
                )
            )
        }

        val core = get("cpu", "core", "auto").lowercase()
        if (core !in SUPPORTED_CORES) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "cpu",
                    "core",
                    "CPU core '$core' is not supported by the Android build configuration."
                )
            )
        }

        val cpuType = get("cpu", "cputype", "auto").lowercase()
        if (cpuType !in SUPPORTED_CPU_TYPES) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "cpu",
                    "cputype",
                    "CPU type '$cpuType' is not recognized."
                )
            )
        }

        val cycles = get("cpu", "cycles", "auto").lowercase().trim()
        val cyclesValid = cycles == "auto" || cycles == "max" ||
            cycles.matches(Regex("^fixed\\s+\\d+$")) ||
            cycles.matches(Regex("^\\d+$")) ||
            cycles.startsWith("auto ") ||
            cycles.startsWith("max ")
        if (!cyclesValid) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "cpu",
                    "cycles",
                    "Invalid cycles syntax '$cycles'. Use auto, max, or 'fixed <number>'."
                )
            )
        }

        val sbType = get("sblaster", "sbtype", "sb16").lowercase()
        if (sbType !in SUPPORTED_SBTYPES) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "sblaster",
                    "sbtype",
                    "Sound Blaster type '$sbType' is invalid."
                )
            )
        }

        val midi = get("midi", "mididevice", "none").lowercase()
        if (midi == "fluidsynth" || midi == "mt32" || midi == "synth") {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.WARNING,
                    "midi",
                    "mididevice",
                    "MIDI device '$midi' requires optional native library build and user-supplied assets."
                )
            )
        }

        val scaler = get("render", "scaler", "normal2x").lowercase().removeSuffix(" forced").trim()
        if (scaler !in SUPPORTED_SCALERS) {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.WARNING,
                    "render",
                    "scaler",
                    "Scaler '$scaler' may not be supported by the current renderer."
                )
            )
        }

        val output = get("sdl", "output", "surface").lowercase()
        if (output == "direct3d" || output == "ddraw" || output == "overlay") {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.ERROR,
                    "sdl",
                    "output",
                    "Output backend '$output' is not supported on Android. Use 'surface', 'texture', or 'opengles'."
                )
            )
        }

        val ne2000 = get("ne2000", "ne2000", "false").lowercase()
        if (ne2000 == "true") {
            issues.add(
                ConfigIssue(
                    ConfigIssue.Severity.WARNING,
                    "ne2000",
                    "ne2000",
                    "Guest networking is opt-in and requires native network backend compilation."
                )
            )
        }

        return issues
    }

    companion object {
        val SUPPORTED_MACHINES = setOf(
            "svga_s3", "svga_s3trio64", "svga_s3virge", "svga_et3000", "svga_et4000",
            "svga_paradise", "vgaonly", "ega", "cga", "mda", "hercules", "tandy", "pcjr",
            "mcga", "pc98"
        )
        val SUPPORTED_CORES = setOf("auto", "normal", "simple", "full", "dynamic")
        val SUPPORTED_CPU_TYPES = setOf(
            "auto", "8086", "8086_prefetch", "80186", "286", "286_prefetch",
            "386", "386_slow", "386_prefetch", "486old", "486", "486_slow",
            "pentium", "pentium_mmx", "pentium_slow", "ppro_slow"
        )
        val SUPPORTED_SBTYPES = setOf("sb16", "sbpro2", "sbpro1", "sb2", "sb1", "gb", "none")
        val SUPPORTED_SCALERS = setOf(
            "none", "normal2x", "normal3x", "normal4x", "advmame2x", "advmame3x",
            "hq2x", "hq3x", "2xsai", "supereagle", "tv2x", "rgb2x", "scan2x"
        )

        val KNOWN_KEYS: Map<String, Set<String>> = mapOf(
            "sdl" to setOf("fullscreen", "autolock", "sensitivity", "output", "vsync", "mapperfile"),
            "dosbox" to setOf("language", "machine", "captures", "memsize", "securemode"),
            "render" to setOf("frameskip", "aspect", "scaler"),
            "cpu" to setOf("core", "cputype", "cycles", "cycleup", "cycledown"),
            "mixer" to setOf("nosound", "rate", "blocksize", "prebuffer"),
            "midi" to setOf("mpu401", "mididevice", "midiconfig"),
            "sblaster" to setOf("sbtype", "sbbase", "irq", "dma", "hdma", "sbmixer", "oplmode", "oplemu"),
            "gus" to setOf("gus", "gusrate", "gusbase", "gusirq", "gusdma"),
            "speaker" to setOf("pcspeaker", "pcrate", "tandy", "disney"),
            "joystick" to setOf("joysticktype", "timed", "autofire", "swap34", "buttonwrap"),
            "dos" to setOf("xms", "ems", "umb", "keyboardlayout", "country"),
            "mouse" to setOf("mouse_capture", "mouse_emulation", "sensitivity")
        )

        fun parse(text: String): DosBoxConfig {
            val sections = linkedMapOf<String, LinkedHashMap<String, String>>()
            val comments = linkedMapOf<String, MutableList<String>>()
            val autoexec = mutableListOf<String>()
            val errors = mutableListOf<String>()

            var currentSection = "__header__"
            var inAutoexec = false

            text.lineSequence().forEachIndexed { idx, rawLine ->
                val line = rawLine.trimEnd('\r')
                val trimmed = line.trim()

                if (inAutoexec) {
                    if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                        inAutoexec = false
                        currentSection = trimmed.substring(1, trimmed.length - 1).trim().lowercase()
                        sections.getOrPut(currentSection) { linkedMapOf() }
                    } else {
                        autoexec.add(line)
                    }
                    return@forEachIndexed
                }

                if (trimmed.isEmpty()) return@forEachIndexed

                if (trimmed.startsWith("#") || trimmed.startsWith(";")) {
                    comments.getOrPut(currentSection) { mutableListOf() }.add(line)
                    return@forEachIndexed
                }

                if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                    currentSection = trimmed.substring(1, trimmed.length - 1).trim().lowercase()
                    if (currentSection == "autoexec") {
                        inAutoexec = true
                    } else {
                        sections.getOrPut(currentSection) { linkedMapOf() }
                    }
                    return@forEachIndexed
                }

                val eq = line.indexOf('=')
                if (eq > 0) {
                    val key = line.substring(0, eq).trim().lowercase()
                    val value = line.substring(eq + 1).trim()
                    if (currentSection == "__header__") {
                        errors.add("Line ${idx + 1}: key '$key' appears outside any [section].")
                    } else {
                        sections.getOrPut(currentSection) { linkedMapOf() }[key] = value
                    }
                } else {
                    errors.add("Line ${idx + 1}: malformed entry '$trimmed'.")
                }
            }

            return DosBoxConfig(sections, comments, autoexec, errors)
        }

        fun createDefault(profile: DosProfileEntity, drives: List<DriveMappingEntity> = emptyList()): DosBoxConfig {
            val cfg = DosBoxConfig()
            cfg.comments["__header__"] = mutableListOf(
                "# MXDosBox-X generated DOSBox-X configuration",
                "# Compatible with upstream dosbox-x-v2026.12.01 (GPLv2)",
                "# Profile: ${profile.name}"
            )
            cfg.set("sdl", "fullscreen", "false")
            cfg.set("sdl", "autolock", "false")
            cfg.set("sdl", "sensitivity", profile.mouseSensitivity.toString())
            cfg.set("sdl", "output", "surface")
            cfg.set("sdl", "vsync", "false")

            cfg.set("dosbox", "machine", profile.machine)
            cfg.set("dosbox", "memsize", profile.memoryMb.toString())
            cfg.set("dosbox", "captures", "capture")
            cfg.set("dosbox", "securemode", if (profile.secureMode) "true" else "false")

            cfg.set("render", "frameskip", "0")
            cfg.set("render", "aspect", "true")
            cfg.set("render", "scaler", profile.scaler)

            cfg.set("cpu", "core", profile.cpuCore)
            cfg.set("cpu", "cputype", profile.cpuType)
            cfg.set("cpu", "cycles", profile.cpuCycles)

            cfg.set("mixer", "nosound", "false")
            cfg.set("mixer", "rate", "44100")
            cfg.set("mixer", "blocksize", "1024")
            cfg.set("mixer", "prebuffer", "25")

            cfg.set("midi", "mpu401", "intelligent")
            cfg.set("midi", "mididevice", profile.midiDevice)

            cfg.set("sblaster", "sbtype", profile.soundDevice)
            cfg.set("sblaster", "sbbase", "220")
            cfg.set("sblaster", "irq", "7")
            cfg.set("sblaster", "dma", "1")
            cfg.set("sblaster", "hdma", "5")
            cfg.set("sblaster", "sbmixer", "true")
            cfg.set("sblaster", "oplmode", "auto")

            cfg.set("gus", "gus", "false")
            cfg.set("speaker", "pcspeaker", "true")
            cfg.set("speaker", "pcrate", "44100")
            cfg.set("speaker", "tandy", "auto")
            cfg.set("joystick", "joysticktype", "auto")
            cfg.set("dos", "xms", "true")
            cfg.set("dos", "ems", "true")
            cfg.set("dos", "umb", "true")
            cfg.set("dos", "keyboardlayout", profile.keyboardLayout)

            cfg.autoexecLines = buildAutoexecForDrives(drives).toMutableList()
            return cfg
        }

        fun buildAutoexecForDrives(drives: List<DriveMappingEntity>): List<String> {
            val lines = mutableListOf<String>()
            lines.add("# Lines in this section will be run at startup.")
            drives.filter { it.isMounted && it.stagedPath.isNotBlank() }.forEach { drive ->
                val letter = drive.driveLetter.uppercase()
                val media = runCatching { DriveMediaType.valueOf(drive.mediaType) }
                    .getOrDefault(DriveMediaType.FOLDER)
                when (media) {
                    DriveMediaType.FOLDER -> {
                        val roFlag = if (drive.readOnly) " -freesize 512" else ""
                        val label = if (drive.volumeLabel.isNotBlank()) " -label ${drive.volumeLabel}" else ""
                        lines.add("mount $letter \"${drive.stagedPath}\"$label$roFlag")
                    }
                    DriveMediaType.FLOPPY_IMG,
                    DriveMediaType.HDD_IMG,
                    DriveMediaType.CD_ISO,
                    DriveMediaType.CD_CUE -> {
                        lines.add("${media.mountCommand} $letter \"${drive.stagedPath}\"")
                    }
                }
            }
            if (drives.any { it.isMounted && it.driveLetter.equals("C", true) && it.stagedPath.isNotBlank() }) {
                lines.add("C:")
            }
            return lines
        }
    }
}
