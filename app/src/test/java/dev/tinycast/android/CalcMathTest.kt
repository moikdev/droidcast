package dev.tinycast.android

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** What Tinycast's own cases, in CalcUpstreamTest, do not say: which text stays a search, and that no text can stall or crash. */
class CalcMathTest {
    @get:Rule val english = EnglishText()
    init { CalcForms.throwsBugs = true }
    private val clock = CalcClock(Instant.parse("2026-07-24T00:18:00Z").atZone(ZoneId.of("UTC")), Locale.US, false)
    private fun ask(query: String) = Calculator.evaluateSearch(query, clock)
    /** A region has a currency for bare amounts, and may write a decimal comma. Neither turns a search into a sum. */
    private val elsewhere = listOf(MoneyFixture.clock("EUR"), MoneyFixture.clock("IDR", CalcNumberFormat.of(',', '.')!!))
    private fun silent(vararg queries: String) = assertEquals(emptyList<String>(), queries.flatMap { q -> (elsewhere + clock).mapNotNull { Calculator.evaluateSearch(q, it) }.map { "$q → ${it.expression} = ${it.result}" } })

    @Test fun appsAndCommandsStaySearches() = silent(
        "Calculator", "Calendar", "Camera", "Chrome", "Clock", "Contacts", "Drive", "Files", "Gmail", "Google", "Maps", "Messages", "Phone", "Photos", "Play Store", "Settings", "YouTube", "YouTube Music", "Google Pay", "Meet",
        "WhatsApp", "Telegram", "Signal", "Slack", "Discord", "Spotify", "Netflix", "TikTok", "X", "Threads", "Reddit", "Uber", "Shazam", "Tinder", "Duolingo", "1Password", "1Weather", "2GIS", "9GAG", "7-Zip", "8 Ball Pool", "2048", "4K Wallpapers",
        "Microsoft 365", "Office 365", "Authenticator", "To Do", "Google One", "Android Auto", "Digital Wellbeing", "Tip Calculator", "Mortgage Calculator", "Unit Converter", "Mean Girls", "Prime Video", "Amazon Prime", "Prime Gaming", "Split", "Splitwise", "Sum Up", "SumUp",
        "Create note", "New note", "Open settings", "Lock screen", "Empty trash", "Search the web", "Start timer", "Pin", "Rename", "Export", "Import", "Clear history", "Toggle dark mode", "Volume up", "Mute", "Share", "Copy", "Paste", "Set an alarm")

    @Test fun singleWordsStaySearches() = silent(
        "mean", "median", "average", "sum", "max", "min", "mode", "range", "prime", "factorial", "square", "root", "sin", "cos", "tan", "log", "ln", "abs", "round", "floor", "ceil", "sign", "sec", "exp", "mod", "gcd", "lcm", "tax", "tip", "vat", "split", "loan", "interest",
        "meter", "meters", "inch", "in", "foot", "feet", "mile", "cup", "cups", "pound", "stone", "ton", "bar", "day", "days", "week", "month", "year", "hour", "minute", "second", "point", "pixel", "byte", "bit", "watt", "volt", "farad", "henry", "tesla", "mole", "gas", "light",
        "pitch", "note", "length", "reverse", "uppercase", "count", "water", "butter", "sugar", "flour", "gold", "density", "speed", "planck", "avogadro", "gravity", "percent", "dozen", "half", "quarter", "million", "k", "m", "g", "c", "f", "x", "am", "pm", "ph", "C4", "A4", "H2O", "CO2", "NaCl")

    @Test fun productsTitlesAndPhrasesStaySearches() = silent(
        "iPhone 15", "iPhone 15 Pro", "Pixel 9", "Pixel 9 Pro XL", "Galaxy S24", "Galaxy S24 Ultra", "PS5", "Xbox 360", "Windows 11", "Android 16", "macOS 26", "USB 3.0", "USB C", "HDMI 2.1", "Wi-Fi 6", "802.11ax", "5G", "4G LTE", "MP3", "MP4", "H.264", "x86", "x64", "arm64", "A4 paper", "B2B", "F1", "F1 24", "C++", "C#",
        "3M", "7 Up", "Boeing 747", "Airbus A320", "Tesla Model 3", "Model S", "BMW M3", "Mazda 3", "Porsche 911", "Formula 1", "24/7 gym near me", "Fahrenheit 451", "1984", "2001 a space odyssey", "300", "21 Jump Street", "8 Mile", "10 Things I Hate About You", "Ocean's 11", "Apollo 13", "The 100",
        "50 Cent", "Maroon 5", "Blink 182", "U2", "Sum 41", "Level 42", "Catch 22", "Channel 4", "BBC 1", "Room 101", "Area 51", "Route 66", "gate 5", "chapter 3", "version 2", "part 2", "season 2", "top 10", "player 2", "round 2", "floor 3", "level 1", "log 100", "max 5", "min 3", "tan 5",
        "2 of 3", "3 of 5", "1 of 2", "1 on 1", "2 in 1", "3 in 1", "two of us", "one piece", "one two three", "one", "seven", "one plus", "one plus 12", "one plus nord", "zero to one", "one million", "nine to five", "forty two", "seven days", "seventy six trombones", "fifty shades", "one on one", "two by four", "three of five", "one hundred years of solitude", "two and a half men", "three musketeers", "eight ball", "ten to one", "five guys", "six feet under", "a million little pieces", "half life", "half life 2", "quarter pounder",
        "day by day", "day to day", "week to week", "year in review", "pi day", "pie", "pi e", "raspberry pi 5", "e book", "e mail", "g suite", "k pop", "c major", "v for vendetta", "a to z", "in my feet", "foot locker", "cup of tea", "pound cake", "stone age", "bar and grill", "light bar", "minute maid",
        "average joe", "average rating", "mean time", "median income", "sum of all fears", "difference between http and https", "product of italy", "prime rib", "prime numbers", "square one", "square enix", "root beer", "root access", "power of now", "to the power of", "split screen", "split pdf", "split between friends",
        "tax return", "tax 2025", "income tax", "tip jar", "vat number", "interest rates", "loan calculator", "mortgage rates", "growth mindset", "double shot", "triple a", "dozen eggs", "per diem", "percent sign", "100 percent juice", "20% off shoes", "0% apr cards", "50% sale",
        "speed test", "speed dating", "mass effect", "mass effect 3", "earth", "mass of the earth in stars", "density of population", "water bottle", "butter chicken", "sugar free", "cups of coffee", "gold price", "length of stay", "length of day", "reverse image search", "reverse osmosis", "uppercase letters", "word count", "count dracula", "number of days", "number of people",
        "how many", "how many people", "how many calories in an egg", "how long is the great wall", "what is love", "what is a mole", "what is c", "convert", "convert pdf to word", "convert mp4 to mp3", "png to jpg", "jpg to pdf", "word to pdf", "text to speech", "usd", "hex", "hex to rgb", "binary", "binary tree", "decimal", "base 10",
        "note 20", "note 10 plus", "a4", "c4", "middle c", "ab 5", "b5 paper", "440", "12:30", "1:1", "16:9", "4:3 video", "4x4 trucks", "2x", "10x engineer", "1080p", "1920x1080p", "720p video", "24 mm lens", "50 mm", "5 star hotels", "100 days of code", "30 day challenge", "10 mile run", "5 km run", "26.2 miles",
        "+44 20 7946 0000", "555-0100 ext 5", "192.168.0.1", "10.0.0.1/24", "v1.2.3", "1.2.3", "2026-W30", "#42", "@home", "user@host", "a/b test", "and/or", "km/h", "n/a", "w/o", "50/50 chance", "9/11 memorial")

    @Test fun workedOutTextIsAnAnswer() {
        // Each of these is close to a search above, and stops being one when it says what to work out.
        for ((query, answer) in listOf("two plus three" to "5", "average of 3, 4 and 8" to "5", "is 7 prime" to "true", "85 + 20% split 3" to "34", "20% tip on 42" to "8.4", "10 million / 4" to "2,500,000", "C4 to hz" to "261.6255653 Hz",
            "2 cups butter to g" to "454 g", "molar mass of H2O" to "18.015 g/mol", "speed of light" to "299,792,458 m/s", "length of \"a b c\"" to "5", "1h 30m + 45m" to "135 min", "1h30min to minutes" to "90 min")) assertEquals(query, answer, ask(query)?.result)
    }

    @Test fun numbersInWordsWork() {
        for ((query, answer) in listOf("two plus three" to "5", "Twenty five times four" to "100", "twenty-five minus seven" to "18", "one hundred and five plus two thousand three hundred" to "2,405", "two million divided by eight" to "250,000",
            "fifteen hundred plus one" to "1,501", "half of eighty" to "40", "average of two and four" to "3", "three squared" to "9", "ten percent of fifty" to "5", "five km to miles" to "3.106855961 mi", "two hours in minutes" to "120 min",
            "zero plus one" to "1", "= forty two" to "42", "one two plus three" to null, "twenty eleven plus one" to null, "one plus one plus" to "2")) assertEquals(query, answer, ask(query)?.result)
        assertEquals("two times three", ask("two times three")?.expression)
    }

    @Test fun anAnswerPutBackInTheSearchBarStaysTheSame() {
        for (query in listOf("12x3", "10 km to mi", "100 c to f", "1/3", "2^70", "1/1000000000000", "-5 kg + 2 kg", "24px to rem", "60 mph * 2 h", "100 km / 2 h", "5 kpa to pa", "50% of 10 gb", "2 tb to gb", "5 ft * 3 ft", "30 mpg to l/100km", "0xff to decimal")) {
            val copy = ask(query)!!.copy
            assertEquals("$query = $copy", copy, ask("= $copy")?.copy)
        }
    }

    @Test fun aCommaGroupsThousandsAndNothingElse() {
        for ((query, answer) in listOf("1,000 + 234" to "1,234", "1,234,567.5 * 2" to "2,469,135", "12,34,567 + 1" to "1,234,568", "1,00,000 / 2" to "50,000", "average of 3,4 and 8" to "5", "average of 1,000 and 3,000" to "2,000",
            // Decimals as written in other languages: no answer is better than 17 or 628.
            "1,5 + 2" to null, "3,14 * 2" to null, "0,125 * 2" to null, "1.234,5 + 1" to null, "1,000 + 2,5" to null, "12,34 + 1" to null, "1,2345 + 1" to null, "1,234,56 + 1" to null)) assertEquals(query, answer, ask(query)?.result)
    }

    @Test fun copiesHaveNoThousandsSeparators() {
        for ((query, shown, copy) in listOf(Triple("1000000000 s to timespan", "1,653 wk 3 day 1 hr 46 min 40 s", "1653 wk 3 day 1 hr 46 min 40 s"), Triple("ratio of 30000 to 21", "10,000 : 7", "10000 : 7"),
            Triple("1234.5 to dms", "1,234° 30′ 0″", "1234° 30′ 0″"), Triple("5000000 s to hms", "1,388h 53m 20s", "1388h 53m 20s"), Triple("5 km to ft and in", "16,404 ft 2.393700787 in", "16404 ft 2.393700787 in"))) {
            assertEquals(query, shown, ask(query)?.result)
            assertEquals(query, copy, ask(query)?.copy)
        }
        for (query in listOf("= 5000m", "download 5000000 gb at 1 mbps")) { assertTrue(query, "," in ask(query)!!.result); assertFalse(query, "," in ask(query)!!.copy) }
    }

    @Test fun quotedTextIsReadAsItWasTyped() {
        for ((query, answer) in listOf("length of \"a  b\"" to "4", "uppercase \"it’s\"" to "IT’S", "reverse \"a\u00a0 b\"" to "b \u00a0a", "\"a  b\"  to  uppercase?" to "A  B", "= length of \"a  b\"" to "4")) assertEquals(query, answer, ask(query)?.result)
        // The card, a copied calculation and Use again in the history show the text that was asked about.
        for (query in listOf("length of \"a  b\"", "uppercase \"it’s 2×3\"", "= reverse \"a  b\"")) assertEquals(query, ask(query)?.expression)
    }

    private fun check(vararg rows: Pair<String, String?>) = assertEquals(rows.joinToString("\n") { (query, expected) -> "$query → $expected" }, rows.joinToString("\n") { (query, _) -> "$query → ${ask(query)?.result}" })

    @Test fun anExponentBelongsToTheUnitItFollows() = check(
        "5 m^3 to l" to "5,000 L", "10 m^2 to ft2" to "107.6391042 ft²", "10 cm^3 to ml" to "10 mL", "2 m^3/s to l/s" to "2,000 L/s", "9.8 m/s^2 to ft/s^2" to "32.15223097 ft/s²", "5 kg * 9.8 m/s^2" to "49 N",
        "1 kg*m/s^2 to n" to "1 N", "= 5 m^2" to "5 m²", "(2 m)^2" to "4 m²", "3 * 2^2" to "12")

    @Test fun kilobytesHaveOneMeaning() = check("100 KB/s to MB/s" to "0.1 MB/s", "100 kB/s to MB/s" to "0.1 MB/s")

    /** A computer keeps 0.1 as a number that is not quite 0.1. That must not show in an answer. */
    @Test fun roundingAndComparingAreDecimal() = check(
        "0.1 + 0.2 - 0.3" to "0", "1.1*3 - 3.3" to "0", "0.1 + 0.2 == 0.3" to "true", "68 f == 20 c" to "true", "1e-10 - 1e-12" to "9.9e-11", "sin(pi)" to "0", "cos(90°)" to "0", "tan(90°)" to null, "sin(1e-20)" to "1e-20",
        "1.005 to 2 dp" to "1.01", "round(1.005, 2)" to "1.01", "0.285 rounded to 2 decimal places" to "0.29", "0.284 rounded to 2 decimal places" to "0.28", "0.3 rounded down to nearest 0.1" to "0.3", "0.29*100 rounded down" to "29",
        "4.35*100 rounded down" to "435", "floor(0.29*100)" to "29", "floor(28.999999)" to "28", "9007199254740991 rounded" to "9,007,199,254,740,991")

    @Test fun aNumberThatLostDigitsHasNoOtherBase() = check(
        "0x20000000000001 to decimal" to "9,007,199,254,740,993", "0x20000000000001 + 0 to hex" to null, "9007199254740991 + 0x2 to hex" to null, "9007199254740992 + 1 - 1 to hex" to null, "9007199254740990 + 1 to hex" to "0x1FFFFFFFFFFFFF")

    @Test fun nothingIsShownAsZeroOrMinusZero() = check("0.0000000001 as fraction" to null, "0 as fraction" to "0", "-0.2 s in minutes and seconds" to "-0.2 s", "-90 s in minutes and seconds" to "-1 min 30 s")

    /** Worked out by hand: a month at 5% charged daily is (1 + 0.05/365)^(365/12) - 1. */
    @Test fun aLoanIsChargedAsOftenAsItSays() = check(
        "monthly payment on 200000 at 5% for 30 years" to "1,073.643246", "monthly payment on 200000 at 5% for 30 years compounded monthly" to "1,073.643246", "monthly payment on 200000 at 5% for 30 years compounded daily" to "1,074.876568")

    @Test fun aListMayHaveACommaBeforeAnd() = check("sum of 1, 2, and 3" to "6", "average of 1, 2, and 3" to "2", "average of 1, 2 and 3" to "2")

    @Test fun constantsCanBeDivided() = check("mass of earth / solar mass" to "3.003414686e-06")

    /** 1 August 2026 is a Saturday, and a week begins on Monday in Germany. */
    @Test fun theFirstDayIsInTheFirstWeekOfItsMonth() {
        val august = CalcClock(Instant.parse("2026-08-01T12:00:00Z").atZone(ZoneId.of("UTC")), Locale.GERMANY, true)
        assertEquals("1", Calculator.evaluateSearch("week of month", august)?.result)
        assertEquals("2", Calculator.evaluateSearch("week of month", august.copy(now = august.now.plusDays(2)))?.result)
    }

    @Test fun numbersTooLargeToWriteHaveNoAnswer() = silent("1e305 to dms", "-1e305 to dms", "1e308 s to hms")

    /** The search field asks on every key, so the worst text allowed must still answer or give up at once. */
    @Test(timeout = 20_000) fun hostileTextIsBounded() {
        val texts = listOf("(".repeat(256), "(".repeat(127) + "1" + ")".repeat(127), "((((1+2".repeat(36), "-".repeat(255) + "1", "~".repeat(250) + "1", "2" + "^9".repeat(120), "9^9^9^9^9^9", "1" + "!".repeat(250), "170!!", "171!", "100000000!", "3" + "%".repeat(250),
            "1e15 choose 5e14", "1000000 choose 500000", "1e308 * 1e308", "1e308^1e308", "1e-308^2", "0^0", "1/0", "0/0", "5 mod 0", "1 << 63", "1 << 1e18", "1 << 64", "-1 >> 70", "9".repeat(256), "0x" + "f".repeat(250), "0b" + "1".repeat(250), "1e" + "9".repeat(250), "1e-" + "9".repeat(250), "." + "0".repeat(250) + "1",
            "sqrt(".repeat(50) + "1" + ")".repeat(50), "sin ".repeat(60) + "1", "sqrt ".repeat(50) + "4", "max(" + "1,".repeat(120) + "1)", "average of " + "1,".repeat(120) + "1", "gcd(1e15, 7)", "lcm(999999999999989, 999999999999947)", "is 999999999999989 prime", "is 9007199254740991 prime", "ratio of 1e15 to 7",
            "1 km ".repeat(50), "1 km * ".repeat(35) + "1 km", "1 m/s/".repeat(40) + "s", "km/".repeat(80) + "h", "5 ft 3 in ".repeat(25), "20% off ".repeat(30) + "50", "(20% off 50) + ".repeat(17) + "1", "((20% off 50) + (10% on 7)) ".repeat(9), "half of ".repeat(30) + "8", "square root of ".repeat(17) + "4",
            "to ".repeat(85), "in ".repeat(85), "of ".repeat(85), "and ".repeat(64), "plus ".repeat(51), "one hundred ".repeat(21), "one billion ".repeat(21), "million ".repeat(32), "a".repeat(256), "molar mass of " + "C".repeat(240), "molar mass of " + "(H".repeat(100), "mass of C999999999999999999999", "H".repeat(200) + " molar mass", "C99999999 to hz", "a4 to hz ".repeat(20),
            "\"${"a ".repeat(120)}\" words", "words in \"" + "a".repeat(240), "reverse \"${"👨‍👩‍👧".repeat(28)}\"", "\"".repeat(255), "10000 at 5% for 1e300 years", "1e300 at 1e300% for 30 years", "loan 1e300 at 5% for 1e9 years", "1 dollar at 0% for 0 years", "split 1 between 0", "split 1 between 1e300", "1 rounded to 1e300", "1.5 to 99999999999 dp", "0.123456789 as fraction", "1e-300 as fraction", "1e300 as fraction",
            "1:1".repeat(80), "5:30 min/km to km/h", "99:59 min/km to mph", "\u0000", "\uFFFF", "\uD83D", "٣ + ٤", "½ + ¼", "²", "2²²", "∞", "√9", "1\u202E+2", "é".repeat(200), "\t \n".repeat(80), "$".repeat(256), "$1+".repeat(85), "€".repeat(100) + "1", "$1 € ".repeat(50), "1 usd to eur ".repeat(19), "1 usd in ".repeat(28) + "eur", "(".repeat(100) + "$1" + ")".repeat(100), "((1 usd to eur) + (1 btc to eur)) ".repeat(7), "1e308 usd to idr", "$1e308 * 10", "1e-308 usd to btc", "$1e300 / $1e-300",
            "usd/".repeat(60) + "eur", "5 usd per ".repeat(25) + "gal", "$5^9999", "split $1e300 between 1e-300", "€" + "1.".repeat(120), "1,".repeat(127) + "1", "1.".repeat(127) + "1", "1.000".repeat(50), ";".repeat(256), "max(" + "1;".repeat(120) + "1)", "1'000".repeat(50), "1\u202F000".repeat(50), "one-half of ".repeat(21) + "8", "=", "= ", "==", "= =", "=" + "(".repeat(255))
        for (text in texts) for (query in listOf(text, "= $text")) for (clock in elsewhere + clock) {
            val start = System.nanoTime()
            val answer = Calculator.evaluateSearch(query, clock)
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("${query.take(40)} took $millis ms", millis < 1_000)
            if (answer != null) { assertFalse(query.take(40), "NaN" in answer.result || "Infinity" in answer.result); assertTrue(query.take(40), answer.result.length <= 512) }
        }
    }

    @Test(timeout = 60_000) fun randomTextNeverThrows() {
        val parts = "0 1 2 3.5 1,000 1e3 0xff 10k ½ million two hundred half dozen + - * / ^ x × ÷ % ! ( ) , = == < >= & | << ~ mod xor choose plus minus times over squared cubed to in as of on off for at per every and between split people tip tax vat what is how many average median sum max( sqrt sin log ln round abs gcd( pi e tau km m cm ft ' \" kg g lb s min h day month year c f k mph km/h j n w v a pa bar hz deg rad px rem ppi mb gib mbps mpg l/100km m2 acre l cup butter water mol H2O C4 Ab5 speed light molar mass fraction hex binary base dp timespan nearest prime ratio today 5pm 7:30 london tokyo unix easter 🎄 ٣ ² ° µ".split(' ') +
            listOf("average of", "sum of", "median of", "square root of", "cube root of", "max(1, 2)", "min(3, 5)", "(1, 2)", "sec(0)", "cos 2 pi", "m^2", "half turn", "jan 5", "mar 1 25", "3/1/25", "to ft and in", "to min and s",
                "$", "€", "£5", "$20", "¥", "usd", "eur", "idr", "npr", "btc", "sats", "xrp", "gold", "try", "all", "top", "usd/hr", "$5/gal", "€1.234,50", "1,5", "1.000", "1’000", "1\u202F000", ";", "to eur", "to usd", "in btc", "per gallon", "exchange rate for", "one-half of", "two-thirds", "chinese new year", "spring festival 2027")
        val random = Random(7)
        repeat(40_000) {
            val query = (0..random.nextInt(8)).joinToString(if (random.nextInt(4) == 0) "" else " ") { parts[random.nextInt(parts.size)] }
            for (text in listOf(query, "= $query")) for (clock in elsewhere + clock) try {
                val answer = Calculator.evaluateSearch(text, clock) ?: continue
                assertFalse("$text is ${answer.result}", "NaN" in answer.result || "Infinity" in answer.result || '\uE000' in answer.result + answer.copy + answer.expression)
            } catch (error: AssertionError) { throw error } catch (error: Throwable) { throw AssertionError("“$text” threw", error) }
        }
    }

    @Test fun everyPrefixOfAQuestionIsQuickAndSafe() {
        val questions = listOf("monthly payment on 300000 at 6.5% for 30 years", "how many cups in 2.5 liters of water", "(20% off 50) + 5 rounded to 2 dp", "average of 10 km, 5 mi and 300 m in km", "molar mass of Ca(OH)2", "5 ft 10 in + 20% to cm")
        questions.forEach { ask(it) }
        val start = System.nanoTime()
        repeat(20) { for (question in questions) for (end in 1..question.length) ask(question.take(end)) }
        val each = (System.nanoTime() - start) / 1e6 / (20 * questions.sumOf { it.length })
        assertTrue("$each ms for each key", each < 20)
    }

    /** What the first audit of this change found. */
    @Test fun answersTheAuditFoundWrong() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        // Exact multiples in two units.
        check("12 in to ft and in" to "1 ft", "24 in to ft and in" to "2 ft", "72 inches to feet and inches" to "6 ft", "11.9999999999 in to ft and in" to "1 ft", "3 tsp to tbsp and tsp" to "1 tbsp", "25 in to ft and in" to "2 ft 1 in",
            "6 ft to yd and ft" to "2 yd", "5280 ft to mi and ft" to "1 mi", "32 oz to lb and oz" to "2 lb", "= 0.609599999999 m" to "2 feet 0 inches")
        // Commas in the brackets of a function.
        check("log(1,000)" to "3", "log(10,000)" to "4", "sqrt(1,000,000)" to "1,000", "sum(1,000, 2,000)" to "3,000", "avg(1,000, 3,000)" to "2,000", "max(1,000, 2,000)" to "2,000", "min(1,500, 2,500)" to "1,500", "gcd(1,000, 2,000)" to "1,000", "round(1,234)" to "1,234",
            "max(5,100)" to "100", "pow(2,100)" to "1.2676506e+30", "gcd(12,180)" to "12", "sum(100,200,300)" to "600", "sum(1,000,2,000)" to null, "sum(1,234,1,000)" to null, "max(sqrt(1,000,000),5)" to "1,000", "sum(1, 2, 3)" to "6", "log(8,2)" to "3")
        // A constant is one value.
        check("speed of light^2" to "8.987551787e+16 (m/s)²", "1 kg * speed of light^2" to "8.987551787e+16 J", "10 * earth radius^2" to "405,896,410,000,000 m²", "1 / avogadro constant" to "1.660539067e-24 mol", "speed of light in km/s" to "299,792.458 km/s", "planck constant * 5" to "3.313035075e-33 J·s")
        // Units that cancel leave a number.
        check("10 km / m" to "10,000", "10 km / m + 1" to "10,001", "(10 km / m) + 1" to "10,001", "10 km / m - 1" to "9,999", "10 km / m + 5000" to "15,000", "round(10.0005 km / m)" to "10,001", "10 km / m * 2" to "20,000", "max(10 km / m, 5)" to "10,000")
        check("log(10, 0)" to null, "log base 0 of 10" to null, "0 to what power is 10" to null, "10 is 0 to what power" to null, "root(0.5, 0)" to null)
        check("12 % (3 + 2)" to "2", "(10 + 2) % (3 + 2)" to "2", "10 % (2 + 1)" to "1", "12 % 5" to "2", "10% (2 + 1)" to "0.3", "10 % (2 + 1)%" to "0.003")
        check("investment required for 50000 at 5%" to null, "investment required for 50000/year at 5%" to "1,000,000", "investment required for 100 kg at 5%" to null)
        check("5 m^(2)" to null, "5 m^+2 + 1 m^2" to "6 m²", "5 m^(2) + 1 m^2" to "6 m²", "5 m^-17" to null, "(5 m)^2" to "25 m²")
        check("9007199254740993.0 - 1 to hex" to null, "255.0 to hex" to "0xFF", "halfway between jan 1 and mar 1 to days" to null)
        assertEquals("1 hour at 2x speed", Calculator.evaluateSearch("1 hour at 2x speed", clock)?.expression)
        check("1 hour at 2x speed" to "0.5 hr", "0x12" to "18", "0b1010" to "10", "0o17" to "15")
    }
    /** Each of these had a wrong number, unit or date, or was a phone number, except where the line above says it stays. */
    @Test fun answersTheSecondAuditFoundWrong() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        // A sum beside a phrase can be read two ways. Brackets say which, and scaling is the same both ways.
        check("5 choose 2 + 1" to null, "5 + 20% off 50" to null, "20% off 50 + 10" to null, "20-3% tip on 85 split 3" to null, "17 to nearest 5 + 1" to null, "1000 at 5% for 10 years + 500" to null,
            "average of 3, 4 and 8 + 1" to null, "5 + 120 / 4 people" to null, "download 10 GB at 100 Mbps + 5 Mbps" to null)
        check("(5 choose 2) + 1" to "11", "(5 + 20)% off 50" to "37.5", "20% off (50 + 10)" to "48", "20% off 50 * 2" to "80", "20% off 50 + 10%" to "44", "5 + 10 as % of 50" to "30%", "average of 3, 4 and (8 + 1)" to "5.333333333",
            "sum of 2*3, 4*5" to "26", "(5 + 120) / 4 people" to "31.25", "120 / 4 people" to "30", "download 5 GB + 5 GB at 100 Mbps" to "13 min 20 s")
        // Only a tax or a markup adds to the amount.
        check("20% discount on 50" to null, "5% commission on 1000" to null, "15% intip on 42" to null, "15% markup on 50" to "57.5", "10% tax on 50" to "55")
        check("average of 10 km and 20 km in miles" to "9.320567884 mi", "sum of 10 km and 20 km in miles" to "18.64113577 mi", "average of 3, 4 and 8" to "5")
        // `5-1/2 in` is often five and a half inches.
        check("5-1/2 in" to null, "20/4/2 m" to null, "1m /1/20s" to null, "31/2/8 as percent" to "193.75%", "1/2 in to mm" to "12.7 mm", "5 1/2 in to mm" to "139.7 mm", "3/8 as percent" to "37.5%")
        // Millions, or meters?
        check("1.5M * 2" to null, "1.5M + 500k" to null, "2B + 3B" to null, "1.5m + 500k" to null, "1.5 m * 2" to "3 m", "1.5m to cm" to "150 cm", "1H 30M + 45M" to "135 min")
        // Bits and bytes, mega and milli.
        check("100 Mb to MB" to "12.5 MB", "100 Mb / 10 Mbps" to "10 s", "1 Gb to MB" to "125 MB", "100 MB/S to MB/s" to "100 MB/s", "5 MWH to kWh" to "5,000 kWh", "5 Mwh to kWh" to "5,000 kWh", "5 Mw to kW" to "5,000 kW", "100 kb to MB" to "0.1 MB")
        check("21683200 square yards >= 7 square miles" to "true", "21683200 square yards == 7 square miles" to "true", "7 fathoms - 12801600 micrometer" to "0 µm")
        // A workday is eight hours and no part of a calendar day.
        check("10 days / 1 workday" to null, "2 workdays in weeks and days" to null, "16 hours / 1 workday" to "2")
        check("90 min to days and hours" to "1.5 hr", "100000 min to days and hours" to "69 day 10.66666667 hr", "200 s in minutes and seconds" to "3 min 20 s", "59.9999 min to min and s" to "60 min", "1500 ms in seconds and ms" to "1 s 500 ms")
        check("450 + -20%" to "360", "450 - -20%" to "540", "-3 km/h + -3 %" to "-2.91 km/h", "0.5 W + -3 % + 0" to "0.485 W")
        // Without brackets a function takes the power and the constant after it.
        check("log 10^3" to "3", "ln e^2" to "2", "round 2.5^2" to "6", "cos 2pi" to "1", "sin pi/2" to "1", "sqrt 16 / 2" to "2", "sqrt 9 + 1" to "4", "sin(pi)/2" to "0")
        check("feet in mile" to "5,280 ft", "days in month" to "30.436875 day", "cm in inches" to "2.54 cm", "Mbps in MBps" to "8 Mbps", "5 cm in inches" to "1.968503937 in")
        check("555-123-4567" to null, "1-800-555-0199" to null, "+62-812-3456-7890" to null, "0812-3456-7890" to null, "030/1234567" to null, "= 555-123-4567" to "-4,135", "555 - 123 - 4567" to "-4,135")
    }
    /** What the audit of the finished change found. */
    @Test fun answersTheThirdAuditFoundWrong() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        // The comma in the brackets is not the list's. This stopped the app while someone typed.
        for (question in listOf("sum of max(1, 2) and 3", "average of (1, 2)", "median of gcd(12, 18), 4 and 5")) for (end in 1..question.length) ask(question.take(end))
        check("average of max(1, 2)" to null, "sum of gcd(12, 18)" to null, "average of (1, 2" to null, "sum of max(1, 2) and 3" to "5", "average of 4, max(1, 2)" to "3")
        // What follows the brackets of a function is not in them.
        check("sqrt(16) m" to "4 m", "sqrt(16) m^2" to "4 m²", "cbrt(8) m^3" to "2 m³", "square root of (16) m^2" to "4 m²", "2*sqrt(9)m" to "6 m", "sqrt(16) m + 1 m" to "5 m", "sqrt(4) km to m" to "2,000 m", "ln(1) km + 5 km" to "5 km",
            "sqrt(9)!" to "6", "exp(0)!" to "1", "sin(0)!" to "1", "abs(-5)!" to "120", "sqrt(100)%" to "0.1", "100 + sqrt(16)%" to "104", "floor(3.9)%" to "0.03", "ceil(2.1)%" to "0.03",
            "sqrt(16 m^2)" to "4 m", "sqrt 16 m^2" to "4 m", "sin(30) deg" to "0.5", "sin(30)°" to "0.5", "sin(30 deg)" to "0.5", "sqrt(9)^2" to "9", "sqrt(9) + 1" to "4", "round(2.567, 1) km" to "2.6 km")
        // A function, or a unit?
        check("2 sec(0)" to "2", "10 + 2 sec(0)" to "12", "10 m * sec(0)" to "10 m", "10 m * sec(pi)" to "-10 m", "2 min(5)" to "10", "10 + 2 min(5)" to "20", "2 min(3, 5)" to "6", "2 max(3, 5)" to "10",
            "3 min (2)" to "6 min", "2 sec (3) + 1 sec" to "7 s", "min (3, 5)" to "3", "5 sec + 5 sec" to "10 s", "5 min + 10 sec" to "310 s", "10 m / sec" to "10 m/s", "3 min * 2" to "6 min")
        // A unit after a constant stays.
        check("cos 2 pi deg" to "0.9939931166", "sin 1 half turn" to "0", "sin 90 half deg" to "0.7071067812", "sqrt 4 pi m^2" to "3.544907702 m", "abs 2 pi m" to "6.283185307 m", "round 2 pi m" to "6 m", "cos 2pi" to "1")
        // Amounts too small for two units.
        check("1e-10 in to ft and in" to "1e-10 in", "-1e-10 in to ft and in" to "-1e-10 in", "3 s to millennia and s" to "3 s", "-3 s to millennia and s" to "-3 s", "0.4 s to min and s" to "0.4 s", "0 s to min and s" to "0 s", "24 in to ft and in" to "2 ft")
        // A year of two digits is a year too.
        check("jan 5 to mar 1 25" to "55 days", "mar 1 25 - jan 5" to "55 days", "jan 5 to 3/1/25" to "55 days", "jan 5 to 1.3.25" to "55 days", "jan 5 25 to mar 1" to "55 days")
        check("sep 1 to apr 1" to "212 days", "nov 30 to jun 1" to "183 days", "apr 1 to sep 1" to "153 days")
        check("0x10000000000000000" to null, "0x10000000000000000 + 1" to null, "0xffffffffffffffff" to "18,446,744,073,709,551,615", "0x000000000000000001f" to "31", "0b${"1".repeat(65)}" to null)
        check("log(1,234)" to "3.09131516", "log(2,500)" to "3.397940009", "log(8,2)" to "3", "log(100, 10)" to "2")
        // A function counts as its value, whatever stands around it.
        for ((function, value) in listOf("sqrt(16)" to 4, "cbrt(8)" to 2, "abs(-5)" to 5, "sec(0)" to 1, "min(3, 5)" to 3, "log(1,000)" to 3, "square root of (16)" to 4))
            for (before in listOf("2 ", "10 + ", "10 m * ", "100 / ", "20% of ")) for (after in listOf("", " m", " m^2", "!", "%", "^2", " pi", "(2)", " sec", " m + 1 m"))
                assertEquals("$before$function$after", ask("$before($value)$after")?.result, ask("$before$function$after")?.result)
        // How a fraction is read does not depend on the words after it.
        check("10 / 2/5" to "1", "10 / 2/5 as %" to "100%", "10 / 2/5 as hex" to "0x1", "10 / 2/5 in hex" to "0x1", "10 / 2/5 in binary" to "0b1", "10 / 1/2 as %" to "500%", "9 ^ 1/2" to "4.5", "9 ^ 1/2 as fraction" to "9/2", "4 ^ 3/2 in binary" to "0b100000",
            "1/2 in to mm" to "12.7 mm", "1/2 in in mm" to "12.7 mm", "1/2 in + 3/4 in" to "1.25 in", "5 3/4 in to cm" to "14.605 cm", "6 2/5 as %" to "640%", "20 - 1 1/2 as fraction" to "37/2")
        check("12 % (3 + 2) % 2" to "0", "100 % (7) % 3" to "2", "50 % (3 + 2) % 3" to "0", "12 % 5 % 2" to "0", "12 % -5" to "2", "12 % (-5)" to "2", "12 % sqrt(25)" to "2", "12% -5" to "-4.88", "12 % - 5" to "-4.88", "10 % (2 + 1)%" to "0.003", "20 % of 50" to "10", "50 % off 20" to "10")
        check("sum(1,000,2, 3)" to null, "sum(1,000, 2,000,3,000)" to null, "sum(1,234,5, 6)" to null, "sum(5,10, 20)" to "35", "sum(1,000, 2,000)" to "3,000", "sum(1, 05)" to "6")
        check("9.007199254740993e15 to hex" to null, "9007199254740993e0 to hex" to null, "9007199254740992.0 to hex" to "0x20000000000000", "0e99999999999999999 + 1" to "1", "1.5e3 to hex" to "0x5DC")
        assertEquals("1", ask("(".repeat(31) + "1" + ")".repeat(31) + "*1")?.result)
        check("10 m / s + 5 s" to null, "10 m/s + 5 s" to null, "1h 30m + 45m" to "135 min")
    }
    /** Lists without spaces, and what else the fourth audit found. */
    @Test fun answersTheFourthAuditFoundWrong() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        // The last comma parts numbers or groups thousands.
        for (question in listOf("average of 3,4,100", "sum of 1,2,100", "median of 1,5,100", "count of 1,2,100", "min of 10,5,100", "gcd of 4,6,100", "sum(5,1,000, 2)", "sum(1,2,100, 5)", "max(1,2,100, 5)", "sum(1, 2,3,400)",
            "average of 200,100,5", "sum of 1,2,100 and 5", "average of 10,20,100", "average of 100,200,300", "average of 1,234", "average of 100,200 and 300", "average of 100,200,300 and 400", "sum(100,200, 300)", "average of 5,10,100 and 200", "sum of 1.5,2,100", "1,2,100 + 5")) check(question to null)
        check("average of 3, 4, 100" to "35.66666667", "average of 3,4 and 8" to "5", "average of 3,4,5" to "4", "average of 10,20,30" to "20", "max(1,2,100)" to "100", "max(100,200,300)" to "300", "sum(5,1000)" to "1,005", "average of 5,10,1000" to "338.3333333")
        check("average of 1,200 and 1,400" to "1,300", "average of 1,200 and 300" to "750", "sum of 150,000 and 500" to "150,500", "sum of 120,500 and 80,250" to "200,750", "sum(1,000, 2,000)" to "3,000", "sum of 1,234,567 and 2" to "1,234,569",
            "12,34,567 + 1" to "1,234,568", "1,234.5 + 1" to "1,235.5", "1,234,567.25 * 2" to "2,469,134.5", "= 1,234" to "1,234", "sum of 1,234.5 and 1" to "1,235.5", "sum of 12,34,567 and 1,000" to "1,235,567", "sum of 12,00,000 and 5" to "1,200,005")
        // Meters are minutes only where nothing divides them by a time.
        check("10 m / 2 s + 5 s" to null, "100 m / 10 s + 5 s" to null, "10 m / (s) + 5 s" to null, "(10 m / s) + 5 s" to null, "10 m^2 / s + 5 s" to null, "500 m / 1 min + 10 s" to null, "10 m per s + 5 s" to null,
            "1h 30m / 2 + 45m" to "90 min", "2 * 30m + 1h" to "2 hr")
        check("12 % pi" to "2.575222039", "5! % (3)" to "0", "5! % sqrt(9)" to "0", "5! % 7" to "1", "12 % −5" to "2", "12 % sqrt (25)" to "2", "12 % 1,000%" to null, "12 % 5e2%" to null, "12 % 1000%" to null, "12 % 1,000" to "12", "12 % 5e0" to "2", "20 % of 50" to "10", "50% pi" to "1.570796327")
        check("log( 1,234)" to "3.09131516", "log(1,234 )" to "3.09131516", "log( 8,2 )" to "3")
        check("zero gravity" to null, "the gravity" to null, "gravity" to null, "one gravity" to null, "two-half" to null, "three-half" to null, "two-step" to null, "70 kg * gravity" to "686.4655 N", "twenty-five plus one" to "26", "the speed of light" to "299,792,458 m/s", "one half" to "0.5")
        assertEquals("Nuuk", CalcZones.label(ZoneId.of("America/Godthab")))
        assertNotNull(ask("time in greenland"))
    }
    @Test fun aSpanTakesItsYearFromItsOtherSide() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        check("jan 5 to mar 1 2025" to "55 days", "jan 5 2025 to mar 1" to "55 days", "mar 1 2025 - jan 5" to "55 days", "dec 25 2025 to jan 5" to "11 days", "dec 25 to jan 5 2025" to "11 days")
        check("dec 25 to jan 5" to "11 days", "days between dec 25 and jan 5" to "11 days", "today to jan 5" to "165 days", "dec 1 to today" to "235 days", "may 1 to may 31" to "30 days")
        check("days between monday and friday" to "4 days", "days between friday and monday" to "3 days")
        check("12/25/2026 - 7/24/2026" to "154 days", "12/25/2026 - 7/24/2026 in weeks" to "22 week", "12/25/2026 + 3" to "28 December", "25/12/2026 - 24/7/2026" to null, "12/25/26 - 7/24/26" to null, "12/25/26 - 1/2" to "-0.4815384615")
    }
    @Test fun answersTheFifthAuditFoundWrong() {
        fun check(vararg answers: Pair<String, String?>) = answers.forEach { (query, expected) -> assertEquals(query, expected, Calculator.evaluateSearch(query, clock)?.result) }
        check("average of .5,4,100" to null, "sum of .5,2,100" to null, "sum of 1e2,2,100" to null, "sum of 0x10,2,100" to null, "average of 100,200 and -300" to null, "average of 100,200 and +300" to null, "average of 1000 and +300" to "650", "sum(100,200, -300)" to null,
            "average of .5, 4, 100" to "34.83333333", "sum of .5,2" to "2.5", "sum of 1e2,2" to "102", "sum of 1,200 and -300" to "900", "max(1e2,2,100)" to "100")
        check("log(1,234.5)" to "3.091491094", "log( 1,000.5 )" to "3.000217093", "log(8,2.5)" to "2.269412392", "sum(1,234.5, 1)" to "1,235.5")
        check("10 m * s^-1 + 5 s" to null, "10 m / (1 + 2 s) + 5 s" to null, "((10 m) / s) + 5 s" to null, "1h 5m 3s / 2 s - 1h" to null, "(1h 30m + 45m) / 2" to "67.5 min", "1h + (30m + 5m) * 2" to "130 min")
        check("pi % -2" to "1.141592654", "pi % 2" to "1.141592654", "pi% -2" to "-1.968584073", "12 % 5k%" to null, "12 % 5k" to "12", "12 % 5 km" to null)
        check("molar mass of (H2O]" to null, "molar mass of [Cu(NH3)4]SO4" to "227.726 g/mol")
    }
    @Test fun aConstantIsNamedOnceWhenSpoken() {
        fun spoken(query: String) = Calculator.evaluateSearch(query, clock)!!.let { spokenCalculation(Command("result", it.result, it.expression, Kind.CALC, badges = it.badges)) }
        assertEquals("speed of light. Result 299,792,458 m/s, Value", spoken("speed of light"))
        assertEquals("the speed of light. Result 299,792,458 m/s, Value", spoken("the speed of light"))
        assertEquals("= the speed of light. Result 299,792,458 m/s, Value", spoken("= the speed of light"))
    }
}
