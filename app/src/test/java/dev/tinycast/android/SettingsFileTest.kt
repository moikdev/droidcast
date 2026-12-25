package dev.tinycast.android

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsFileTest {
    @get:Rule val english = EnglishText()

    private val ctrlAlt = ShortcutRules.CTRL or ShortcutRules.ALT
    private val palette = KeyChord(KeyEvent.KEYCODE_SPACE, ShortcutRules.CTRL)
    private val names = CommandNames(
        mapOf("calculator" to "Calculator", "new-note" to "Create a note", "backup" to "Backup and restore", "system:wifi" to "Wi-Fi settings"),
        mapOf("calculator" to "calc", "new-note" to "note", "backup" to "", "system:wifi" to ""))
    private val app = AppSettings(
        mapOf(ShortcutRules.PALETTE to palette, "calculator" to KeyChord(KeyEvent.KEYCODE_C, ctrlAlt), "notes:secret" to KeyChord(KeyEvent.KEYCODE_N, ctrlAlt), "ext:abc/run" to KeyChord(KeyEvent.KEYCODE_E, ctrlAlt)),
        setOf("calculator", "system:wifi", "clips:secret"), mapOf("backup" to "bk", "links:secret" to "gg", "app:com.example/com.example.Main" to ""),
        listOf("grinning", "tada"), 6)
    private val base = app.mirrored()

    private fun read(text: String, from: MirroredSettings = base) = SettingsFileSchema.read(SettingsFileFormat.parse(text), from, names.titles.keys)
    private fun plan(text: String, current: AppSettings = app, prefer: SettingsSide? = null, links: Map<String, String> = emptyMap()) =
        SettingsFilePlan.make(base, current, read(text), names, links, prefer)
    private fun error(text: String) = assertThrows(SettingsFileError::class.java) { SettingsFileFormat.parse(text) }.message!!
    private val written = SettingsFileSchema.write(base)

    @Test fun theWrittenFileIsReadableAndHoldsNoUserContent() {
        assertEquals("""
            {
              "general": {
                "launcherShortcut": "ctrl+space"
              },
              "launcher": {
                "pins": [
                  "calculator",
                  "system:wifi"
                ]
              },
              "commands": {
                "builtIn": {
                  "backup": {
                    "shortcut": null,
                    "alias": "bk"
                  },
                  "calculator": {
                    "shortcut": "ctrl+alt+c"
                  }
                }
              },
              "systemSettings": {
                "panes": {}
              },
              "systemActions": {
                "actions": {}
              },
              "applications": {
                "apps": {
                  "com.example/com.example.Main": {
                    "shortcut": null,
                    "alias": null
                  }
                }
              },
              "emoji": {
                "gridColumns": 6,
                "favorites": [
                  "grinning",
                  "tada"
                ]
              }
            }

        """.trimIndent(), written)
        listOf("secret", "ext:", "abc/run", "gg").forEach { assertFalse(it, written.contains(it)) }
    }

    @Test fun readingBackChangesNothingAndNeverWritesAgain() {
        val contents = read(written, AppSettings().mirrored())
        assertEquals(base, contents.values); assertTrue(contents.issues.isEmpty())
        assertEquals(app, app.with(contents.values))
        val plan = plan(written)
        assertEquals(app, plan.settings); assertNull(plan.text); assertTrue(plan.conflicts.isEmpty())
    }

    @Test fun theFileIsTheSameInEveryLanguage() {
        AppLanguage.entries.forEach { language ->
            Languages.use(FileWords(language.tag), FileWords("en"))
            assertEquals(language.tag, written, SettingsFileSchema.write(base))
            val contents = read(written, AppSettings().mirrored())
            assertEquals(language.tag, base, contents.values); assertTrue(contents.issues.isEmpty())
            assertNull(language.tag, plan(written).text)
        }
        Languages.use(FileWords("de"), FileWords("en"))
        val taken = plan("""{ "commands": { "builtIn": { "backup": { "alias": "note" } } } }""").issues.single()
        assertEquals("commands.builtIn.backup.alias", taken.key)
        assertEquals("Zeile 1, commands.builtIn.backup.alias: „note“ wird bereits von Create a note verwendet.", taken.summary.text)
    }

    @Test fun onlyPlainCommandsHaveAPlaceInTheFile() {
        listOf("notes:a", "links:a", "clips:a", "snippets:a", "files:a", "files:index:a", "ext:a/b", ShortcutRules.PALETTE, "result", "web", "backup-write", "future:thing", "app:", "system:", "Has Space", "")
            .forEach { assertNull(it, SettingsFileSchema.recordPath(it)) }
        assertEquals(listOf("applications", "apps", "a.b/c"), SettingsFileSchema.recordPath("app:a.b/c"))
        assertEquals(listOf("systemSettings", "panes", "wifi"), SettingsFileSchema.recordPath("system:wifi"))
        // Pins, aliases and shortcuts of system actions travel under Tinycast's own key.
        SystemActions.available(36).forEach { assertEquals(listOf("systemActions", "actions", it.key), SettingsFileSchema.recordPath(it.id)) }
    }

    @Test fun contentIdentitiesInTheFileAreReportedAndNeverApplied() {
        val plan = plan("""{ "launcher": { "pins": ["calculator", "system:wifi", "notes:other", "ext:abc/run"] },
            "commands": { "builtIn": { "backup": {"alias":"bk"}, "calculator": {}, "links:secret": { "alias": "zz" }, "global:palette": { "shortcut": null } } },
            "extensions": { "consent": true } }""")
        assertEquals(app, plan.settings); assertNull(plan.text)
        assertEquals(listOf("launcher.pins", "launcher.pins", "commands.builtIn.links:secret", "commands.builtIn.global:palette", "extensions"), plan.issues.map { it.key })
    }

    @Test fun syntaxProblemsNameTheLine() {
        assertEquals("Line 3: remove the comma before }.", error("{\n  \"emoji\": {},\n}"))
        assertEquals("Line 3: a comma or } is missing before this line's text.", error("{\n  \"a\": 1\n  \"b\": 2\n}"))
        assertEquals("Line 2: comments can't be used in this file.", error("{\n  // hi\n}"))
        assertEquals("Line 2: a closing double quote is missing.", error("{\n  \"a: 1\n}"))
        assertEquals("Line 3: “a” appears twice.", error("{\n  \"a\": 1,\n  \"a\": 2\n}"))
        assertEquals("Line 2: put “automatic” in double quotes.", error("{\r\n  \"a\": automatic\r\n}"))
        assertEquals("Line 2: there is extra text after the last }.", error("{}\n{}"))
        assertEquals("Line 1: use double quotes, not single quotes.", error("{\"a\": 'b'}"))
        assertEquals("Line 1: the file must start with { and hold one JSON object.", error("[1]"))
        assertEquals("The file is empty.", error(" \n"))
        listOf("{", "{\"a\"", "{\"a\":", "{\"a\":1", "[", "{\"a\":[1", "{\"a\":\"\\", "{\"a\":\"\\u12", "{\"a\":\"\\q\"}", "{\"a\":01}", "{\"a\":+1}", "{\"a\":1.}", "{\"a\":NaN}", "{\"a\":,}", "nul", "\"a\"", "{\"a\":\"\t\"}", "{a:1}")
            .forEach { error(it) }
    }

    @Test(timeout = 5000) fun hostileInputIsBounded() {
        assertTrue(error("{\"a\":" + "[".repeat(500_000)).contains("too many nested brackets"))
        error("{\"a\":" + "9".repeat(900_000) + "}")
        SettingsFileFormat.parse("{\"a\":[" + "0,".repeat(400_000) + "0]}")
        assertThrows(SettingsFileError::class.java) { SettingsFileFormat.decode(ByteArray(SettingsFileFormat.MAX_BYTES + 1) { ' '.code.toByte() }) }
        assertThrows(SettingsFileError::class.java) { SettingsFileFormat.decode(byteArrayOf(0x7b, 0xff.toByte(), 0x7d)) }
        assertThrows(SettingsFileError::class.java) { read("{\"launcher\":{\"pins\":[" + "\"a\",".repeat(5000) + "\"a\"]}}") }
        val many = (0 until 5000).joinToString(",") { "\"c$it\":{\"alias\":\"same\"}" }
        assertEquals(5000 - 1, plan("{\"commands\":{\"builtIn\":{$many}}}").issues.count { it.key.endsWith(".alias") })
        val chords = (0 until 3000).joinToString(",") { "\"c$it\":{\"shortcut\":\"ctrl+alt+c\"}" }
        assertEquals(app.shortcuts.size, plan("{\"commands\":{\"builtIn\":{$chords}}}").settings.shortcuts.size)
    }

    @Test fun textSurvivesParsingAndPrinting() {
        val text = "{\n  \"x\": \"q\\\" b\\\\ n\\n t\\t \\u0001 \\ud800 é 😀\",\n  \"n\": -1.50e+3,\n  \"e\": []\n}\n"
        val root = SettingsFileFormat.parse("\uFEFF$text")
        assertEquals("q\" b\\ n\n t\t \u0001 \ud800 é 😀", (root.members["x"] as Json.Text).value)
        assertEquals(text, SettingsFileFormat.print(root))
    }

    @Test fun badValuesKeepCurrentSettingsWhileGoodOnesApply() {
        val plan = plan("""{
          "general": { "launcherShortcut": "q" },
          "emoji": {
            "gridColumns": 11,
            "favorites": ["tada"],
            "skinTone": "dark"
          },
          "commands": { "builtIn": {
            "backup": { "alias": "Two words", "shortcut": "ctrl+alt+b" },
            "calculator": "none"
          } }
        }""")
        assertEquals(palette, plan.settings.shortcuts[ShortcutRules.PALETTE]); assertEquals(6, plan.settings.emojiColumns)
        assertEquals(listOf("tada"), plan.settings.emojiFavorites); assertEquals("bk", plan.settings.aliases["backup"])
        assertEquals(KeyChord(KeyEvent.KEYCODE_B, ctrlAlt), plan.settings.shortcuts["backup"]); assertEquals(app.shortcuts["calculator"], plan.settings.shortcuts["calculator"])
        assertEquals(listOf(2 to "general.launcherShortcut", 4 to "emoji.gridColumns", 6 to "emoji.skinTone", 9 to "commands.builtIn.backup.alias", 10 to "commands.builtIn.calculator"),
            plan.issues.map { it.line to it.key })
        assertNull("Reading never rewrites the file", plan.text)
        assertEquals("Line 4, emoji.gridColumns: Use a number from 1 to 10, or \"automatic\".", plan.issues[1].summary.text)
    }

    @Test fun omittedKeysKeepValuesAndOmittedRecordsClearThem() {
        assertEquals(app, plan("{}").settings)
        val cleared = plan("""{ "commands": { "builtIn": { "backup": {} } } }""").settings
        assertNull(cleared.shortcuts["calculator"]); assertEquals("bk", cleared.aliases["backup"])
        assertEquals(app.shortcuts["notes:secret"], cleared.shortcuts["notes:secret"]); assertEquals("gg", cleared.aliases["links:secret"])
        assertEquals("", plan("""{ "commands": { "builtIn": { "backup": {"alias": null}, "calculator": {} } } }""").settings.aliases["backup"])
    }

    @Test fun anAppChangeTouchesOnlyItsKeyAndKeepsUnknownOnes() {
        val text = written.replace("\"gridColumns\": 6", "\"future\": {\"a\": [1, null]}, \"gridColumns\": 6")
        val plan = plan(text, app.copy(emojiColumns = 8))
        assertEquals(written.replace("\"gridColumns\": 6", "\"future\": {\n      \"a\": [\n        1,\n        null\n      ]\n    },\n    \"gridColumns\": 8"), plan.text)
        assertNull(plan(plan.text!!, app.copy(emojiColumns = 8)).text)
    }

    @Test fun changesOnBothSidesMergeUnlessTheyMeet() {
        val file = written.replace("\"gridColumns\": 6", "\"gridColumns\": 4")
        val merged = plan(file, app.copy(pins = app.pins + "backup"))
        assertTrue(merged.conflicts.isEmpty()); assertEquals(4, merged.settings.emojiColumns)
        assertTrue("backup" in merged.settings.pins); assertTrue(merged.text!!.contains("\"backup\",")); assertTrue(merged.text!!.contains("\"gridColumns\": 4"))

        val mine = app.copy(emojiColumns = 9)
        assertEquals(listOf(SettingChange("emoji.gridColumns", Json.Number("9"), Json.Number("4"))), plan(file, mine).conflicts)
        plan(file, mine, SettingsSide.FILE).let { assertEquals(4, it.settings.emojiColumns); assertNull(it.text) }
        plan(file, mine, SettingsSide.APP).let { assertEquals(9, it.settings.emojiColumns); assertEquals(written.replace("\"gridColumns\": 6", "\"gridColumns\": 9"), it.text) }
        assertTrue("The same change on both sides agrees", plan(file, app.copy(emojiColumns = 4)).conflicts.isEmpty())
    }

    @Test fun anUnusableEditIsNotOverwrittenWithoutAsking() {
        val file = written.replace("\"gridColumns\": 6", "\"gridColumns\": \"huge\"")
        val mine = app.copy(emojiColumns = 9)
        assertEquals(listOf(Triple("emoji.gridColumns", "9", "huge (can't be used)")), plan(file, mine).conflicts.map { Triple(it.key, it.app, it.file) })
        assertTrue(plan(file, app.copy(pins = emptySet())).text!!.contains("\"huge\""))
        assertEquals(6, plan(file, mine, SettingsSide.FILE).settings.emojiColumns)
        assertTrue(plan(file, mine, SettingsSide.APP).text!!.contains("\"gridColumns\": 9"))
    }

    @Test fun writingIntoAFileWithoutAMapKeepsItsOtherRecords() {
        val changed = app.copy(aliases = app.aliases + ("backup" to "safe"))
        val text = plan("""{ "emoji": {} }""", changed).text!!
        assertEquals(changed, app.with(read(text).values))
        assertTrue(read(text).issues.isEmpty()); assertFalse(text.contains("gridColumns"))
        val partial = plan("""{ "commands": { "builtIn": { "backup": {}, "calculator": { "note": 1 } } } }""", app.copy(aliases = app.aliases + ("calculator" to "sum"))).text!!
        assertEquals(app.shortcuts["calculator"], app.with(read(partial).values).shortcuts["calculator"])
    }

    @Test fun removingTheLastValueRemovesTheRecordButNotUnknownFields() {
        val none = app.copy(shortcuts = app.shortcuts - "calculator", aliases = app.aliases - "backup")
        val text = plan(written.replace("\"shortcut\": \"ctrl+alt+c\"", "\"shortcut\": \"ctrl+alt+c\", \"mine\": true"), none).text!!
        assertFalse(text.contains("backup")); assertTrue(text.contains("\"mine\": true"))
        assertEquals(none, none.with(read(text, none.mirrored()).values))
    }

    @Test fun takenAliasesAndShortcutsAreRefusedAndStayInTheFile() {
        val text = """{ "commands": { "builtIn": {
          "backup": { "alias": "note" },
          "calculator": { "shortcut": "ctrl+alt+n", "alias": "gg" } } },
          "systemSettings": { "panes": { "wifi": { "alias": "web", "shortcut": "ctrl+space" } } } }"""
        val plan = plan(text, links = mapOf("links:x" to "web"))
        assertEquals(app, plan.settings); assertNull(plan.text)
        assertEquals(listOf(
            "Line 2, commands.builtIn.backup.alias: “note” is already used by Create a note.",
            "Line 3, commands.builtIn.calculator.shortcut: “ctrl+alt+n” is already used by one of your notes.",
            "Line 3, commands.builtIn.calculator.alias: “gg” is already used by one of your quicklinks.",
            "Line 4, systemSettings.panes.wifi.shortcut: “ctrl+space” is already used by the palette.",
            "Line 4, systemSettings.panes.wifi.alias: “web” is already used by one of your quicklinks.").toSet(), plan.issues.map { it.summary.text }.toSet())
        val next = SettingsFilePlan.make(plan.settings.mirrored(), plan.settings, read(text), names, mapOf("links:x" to "web"))
        assertNull("A refused value never causes a write", next.text); assertEquals(plan.issues, next.issues)
    }

    @Test fun shortcutsCanSwapAndARefusedChainFallsBackTogether() {
        val current = AppSettings(mapOf("backup" to KeyChord(KeyEvent.KEYCODE_A, ctrlAlt), "calculator" to KeyChord(KeyEvent.KEYCODE_B, ctrlAlt), "notes:x" to KeyChord(KeyEvent.KEYCODE_C, ctrlAlt)))
        fun apply(backup: String, calculator: String): Pair<AppSettings, Int> {
            val contents = read("""{"commands":{"builtIn":{"backup":{"shortcut":"$backup"},"calculator":{"shortcut":"$calculator"}}}}""", current.mirrored())
            return SettingsFilePlan.make(current.mirrored(), current, contents, names).let { ShortcutRules.validate(ShortcutConfiguration(it.settings.shortcuts)); it.settings to it.issues.size }
        }
        assertEquals(current.shortcuts["calculator"], apply("ctrl+alt+b", "ctrl+alt+a").first.shortcuts["backup"])
        // The calculator can't have C, so it keeps B, so backup can't have B either.
        assertEquals(current to 2, apply("ctrl+alt+b", "ctrl+alt+c"))
        assertEquals(1, apply("double-tap ctrl", "double-tap left ctrl").second)
        assertEquals(0, apply("double-tap right ctrl", "double-tap left ctrl").second)
    }

    @Test fun everyAllowedShortcutHasASpelling() {
        val chords = (0..300).flatMap { key -> (0..15).map { KeyChord(key, it) } }.filter { ShortcutRules.error(it) == null } +
            listOf(ShortcutRules.CTRL, ShortcutRules.ALT, ShortcutRules.SHIFT, ShortcutRules.META).flatMap { m -> ModifierSide.entries.map { ShortcutRules.doubleTap(m, it) } }
        assertTrue(chords.size > 400)
        chords.forEach { assertEquals(ChordSpelling.write(it), it, ChordSpelling.read(ChordSpelling.write(it))) }
        assertEquals(chords.size, chords.map(ChordSpelling::write).toSet().size)
        assertEquals(KeyChord(KeyEvent.KEYCODE_V, ShortcutRules.META or ShortcutRules.SHIFT), ChordSpelling.read(" Shift + CMD + v "))
        listOf("", "+", "ctrl+", "ctrl", "v+ctrl", "hyper+a", "ctrl+plus", "double-tap", "double-tap a", "double-tap middle ctrl", "ctrl++").forEach { assertNull(it, ChordSpelling.read(it)) }
    }

    @Test fun unknownCommandsAreReportedButStayForLater() {
        val plan = plan(written.replace("\"backup\": {", "\"calulator\": {\"alias\":\"zz\"}, \"backup\": {"))
        assertEquals(listOf("commands.builtIn.calulator"), plan.issues.map { it.key }); assertEquals("zz", plan.settings.aliases["calulator"])
    }
}
