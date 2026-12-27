package id.homebase.api.util

import kotlin.test.Test
import kotlin.test.assertEquals

/** The contract of [truncateToGraphemes], run on every platform: the last character is always whole. */
class TruncateToGraphemesTest {

    /** One reader's character each, however many code points it takes. */
    private val characters = mapOf(
        "emoji" to "😀",
        "skin tone" to "👋🏽",
        "family" to "👨‍👩‍👧‍👦",
        "profession with a skin tone" to "👩🏾‍⚕️",
        "rainbow flag" to "🏳️‍🌈",
        "flag" to "🇩🇰",
        "flag of tags" to "🏴󠁧󠁢󠁳󠁣󠁴󠁿",
        "keycap" to "1️⃣",
        "variation selector" to "❤️",
        "combining accent" to "é",
        "two accents" to "ẹ́",
        "Hindi vowel sign" to "हि",
        "Hindi virama" to "क्",
        "Hindi conjunct" to "क्षे",
        "Thai tone and vowel" to "ที่",
        "Thai am" to "น้ำ",
        "Hebrew letter" to "ש",
        "Hebrew with a point" to "שׁ",
        "Arabic letter" to "م",
        "decomposed Hangul, as in file names from a Mac" to "한",
        "line break" to "\r\n",
    )

    @Test
    fun aCutBeforeInsideAndAfterACharacterKeepsItWhole() {
        characters.forEach { (name, character) ->
            val text = "ab${character}cd"
            assertEquals("ab", text.truncateToGraphemes(2), "$name, before it")
            assertEquals("ab$character", text.truncateToGraphemes(3), "$name, on it")
            assertEquals("ab${character}c", text.truncateToGraphemes(4), "$name, after it")
            assertEquals(text, text.truncateToGraphemes(5), "$name, all of it")
            assertEquals("ab$character", "ab$character".truncateToGraphemes(3), "$name, last")
        }
    }

    @Test
    fun theSameCharacterInARowIsCountedOneByOne() {
        // Two flags in a row are four letters, so a wrong start pairs the wrong ones. A bare virama joins what follows it.
        (characters - "Hindi virama").forEach { (name, character) ->
            assertEquals(character.repeat(2), character.repeat(3).truncateToGraphemes(2), name)
        }
    }

    @Test
    fun oddRegionalLettersPairFromTheStart() {
        val denmark = "🇩🇰"
        assertEquals(denmark, (denmark + "🇩").truncateToGraphemes(1))
        assertEquals(denmark + "🇩", (denmark + "🇩").truncateToGraphemes(2))
    }

    @Test
    fun rightToLeftTextIsCutInReadingOrder() {
        assertEquals("של", "שלום".truncateToGraphemes(2))
        assertEquals("مر", "مرحبا".truncateToGraphemes(2))
    }

    @Test
    fun aLoneSurrogateNeverEndsTheResult() {
        assertEquals("ab", "ab\uD83Dcd".truncateToGraphemes(3))
        assertEquals("ab", "ab\uDE00cd".truncateToGraphemes(3))
        assertEquals("ab\uD83Dc", "ab\uD83Dcd".truncateToGraphemes(4))
        assertEquals("ab", "ab\uD83D".truncateToGraphemes(10))
        assertEquals("", "\uD83D\uD83D".truncateToGraphemes(1))
        assertEquals("ab😀", "ab😀\uDE00".truncateToGraphemes(4))
    }

    @Test
    fun emptyAndShortTexts() {
        assertEquals("", "".truncateToGraphemes(5))
        assertEquals("  ", "     ".truncateToGraphemes(2))
        assertEquals("abc", "abc".truncateToGraphemes(3))
        assertEquals("abc", "abc".truncateToGraphemes(Int.MAX_VALUE))
        assertEquals("", "abc".truncateToGraphemes(0))
        assertEquals("", "abc".truncateToGraphemes(-1))
    }

    @Test
    fun aLineBreakIsACharacterNothingAttachesTo() {
        assertEquals("a\n", "a\nb".truncateToGraphemes(2))
        assertEquals("a\n", "a\ńb".truncateToGraphemes(2))
    }

    @Test
    fun joinersDoNotGlueLettersTogether() {
        assertEquals("a‍", "a‍b".truncateToGraphemes(1))
        assertEquals("😀", "😀😀".truncateToGraphemes(1))
    }
}
