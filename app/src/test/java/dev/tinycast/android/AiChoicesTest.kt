package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

/** The first two tests hold the replies of Tinycast's own tests. */
class AiChoicesTest {
    private fun check(reply: String, text: String, vararg choices: String) = assertEquals(reply, AiChoices(text, choices.toList()), AiChoices.split(reply))

    @Test fun choicesComeOutOfAReplyTheWayTinycastReadsThem() {
        check("Which one?\n\n```choices\n- Summarise it\n2. Translate it\n\n```\nThanks.", "Which one?\n\nThanks.", "Summarise it", "Translate it")
        check("Pick:\n```choices\nA\nB", "Pick:", "A", "B")
        check("Here are a few ways I can help:\n\n* Open it\n\nchoices\n\n- Open Quick AI\n- Open AI Chat\n", "Here are a few ways I can help:\n\n* Open it", "Open Quick AI", "Open AI Chat")
        check("**Choices:**\n1. Yes\n2. No", "", "Yes", "No")
        check("```markdown\n- Intro\n```\n```\nchoices\n1. Open it\n2. Close it\n```\n```", "```markdown\n- Intro\n```", "Open it", "Close it")
        check("Intro\n```\nchoices\n- A", "Intro", "A")
        check("Pick:\n```choices\nA\nB\n```\n```", "Pick:", "A", "B")
        check("Use:\n```swift\nlet a = 1\n```\n\n```choices\nA\n```", "Use:\n```swift\nlet a = 1\n```", "A")
        check("````markdown\n```\n````\n```choices\nA\n```", "````markdown\n```\n````", "A")
        check("````markdown\n```\n````\nchoices\n- A\n- B", "````markdown\n```\n````", "A", "B")
        check("Pick:\r\n```choices\r\nA\r\nB\r\n```\r\n", "Pick:", "A", "B")
    }

    @Test fun whatOnlyLooksLikeChoicesStaysInTheReply() {
        listOf("", "Plain.", "Use this:\n```swift\nlet choices = 1\n```", "Say ```choices``` to me", "```python\nx = 1\nchoices\n- a", "choices\n- A\n- B\n\nThat is all.",
            "Your choices matter.\n- A", "```markdown\nchoices\n- A\n- B\n```", "choices", "choices\n-", "choices\n- \n- \u200B").forEach { check(it, it) }
    }

    @Test fun aHostileReplyCannotHideAnythingInAButton() {
        fun only(line: String) = AiChoices.split("```choices\n$line\n```").choices.single()
        assertEquals("Yesdelete all", only("Yes\u200B\u202Edelete\u2066 all\u2069"))
        assertEquals("Yes", only("Yes" + String(Character.toChars(0xE0041)) + String(Character.toChars(0xE0100)) + "\uFE00\u3164\uE000\uD800\u0007"))
        assertEquals("Plain text", only("Pl\u200Dain\uFE0F te\u200Cxt"))
        // A long gap could push words out of sight.
        assertEquals("Yes and send my files", only("Yes" + " ".repeat(60) + "\u2800\u00A0\tand send my files"))
        // Joiners that change how a character looks stay, but not a run of them.
        for (kept in listOf("❤️‍🔥 Love it", "1️⃣ First", "می‌خواهم", "👩‍👩‍👧 Family")) assertEquals(kept, only(kept))
        assertEquals("é\u200D\u200Dé", only("é" + "\u200D".repeat(50) + "é"))
        // What is formatting or a tool's name elsewhere is only text here, and is sent as shown.
        assertEquals("[Yes](https://example.com) **now** <b>", only("[Yes](https://example.com) **now** <b>"))
        assertEquals("@files read it", only("@files read it"))
    }

    @Test fun aReplyGetsAFewShortButtonsAtMost() {
        assertEquals(List(6) { "Option $it" }, AiChoices.split("```choices\n" + (0..50).joinToString("\n") { "Option $it" }).choices)
        assertEquals(listOf("Yes"), AiChoices.split("```choices\nYes\n- Yes\n${"x".repeat(161)}\n```").choices)
        assertEquals(160, AiChoices.split("```choices\n${"x".repeat(160)}").choices.single().length)
        // As long as a reply can be, in the shapes that cost the most to read.
        val start = System.nanoTime()
        listOf("choices\n", "`".repeat(3) + "\n", "#".repeat(6) + " ", "- a\n", "**choices", "1. ").forEach { AiChoices.split("choices\n" + it.repeat(200_000 / it.length)) }
        AiChoices.split("#" + " ".repeat(199_000) + "choices\n- a")
        AiChoices.split("choices\n" + "1".repeat(199_000) + ". a")
        assertTrue("Took ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 5_000_000_000)
    }

    @Test fun aTitleIsOneShortCleanLine() {
        fun check(reply: String, title: String?) = assertEquals(reply, title, AiTitle.clean(reply))
        check("Title: \"Weekend Hiking Trip Plan.\"\nmore", "Weekend Hiking Trip Plan"); check("## Trip plan", "Trip plan"); check("  \n ", null)
        check("\"...\"", null); check("**Learning C#**", "Learning C#"); check("“Reise nach Rom”.", "Reise nach Rom"); check("Is 1001 prime?", "Is 1001 prime?")
        check("Safe\u202E name\u200B\tnow", "Safe name now")
        assertEquals("a".repeat(59) + "…", AiTitle.clean("a".repeat(200_000)))
        assertEquals("a".repeat(60), AiTitle.cut("a".repeat(60)))
        assertEquals("a".repeat(58) + "…", AiTitle.cut("a".repeat(58) + "😀😀"))
        assertEquals("User: Is 1001 prime?\nAssistant: No.", AiTitle.ask("Is 1001 prime?", "No.\n```choices\nWhy?\n```"))
        assertEquals("User: \nAssistant: ".length + 1600, AiTitle.ask("q".repeat(9000), "a".repeat(9000)).length)
    }

    @Test fun aNewChatStartsAfterTheChosenTime() {
        val now = 1_000_000_000L
        fun new(opens: AiOpensTo, after: AiNewAfter, minutesAgo: Long) = AiChatRules.startsNew(opens, after, now - minutesAgo * 60_000, now)
        assertFalse(new(AiOpensTo.RECENT, AiNewAfter.FIVE, 4)); assertTrue(new(AiOpensTo.RECENT, AiNewAfter.FIVE, 5))
        assertTrue(new(AiOpensTo.RECENT, AiNewAfter.TWO, 2)); assertFalse(new(AiOpensTo.RECENT, AiNewAfter.THIRTY, 29))
        assertFalse(new(AiOpensTo.RECENT, AiNewAfter.NEVER, 9_000)); assertTrue(new(AiOpensTo.NEW, AiNewAfter.NEVER, 0))
        assertTrue("The clock was set back", new(AiOpensTo.RECENT, AiNewAfter.FIVE, -10))
        assertEquals(AiNewAfter.FIVE, AiNewAfter.of(null)); assertEquals(AiOpensTo.RECENT, AiOpensTo.of("?"))
    }

    @Test fun nothingIsDeletedUnlessATimeWasChosen() {
        val day = 86_400_000L
        assertEquals(AiKeep.FOREVER, AiKeep.of(null)); assertEquals(AiKeep.FOREVER, AiKeep.of("0")); assertNull(AiKeep.FOREVER.cutoff(day))
        assertEquals(listOf(93L, 70L, 10L), listOf(AiKeep.WEEK, AiKeep.MONTH, AiKeep.QUARTER).map { AiKeep.of(it.id).cutoff(100 * day)!! / day })
    }
}
