package id.homebase.api.util

/**
 * The first [maxCharacters] characters as a reader counts them, never ending inside one: an emoji with its skin tone, a
 * ZWJ family, a flag, a keycap, a letter with its accents and an Indic or Hangul syllable each stay whole or go. Nor does
 * it end in half a surrogate pair that was already in the text.
 *
 * Follows the grapheme clusters of Unicode's UAX #29. Combining marks outside the BMP are known for emoji only.
 */
fun String.truncateToGraphemes(maxCharacters: Int): String {
    var end = 0
    var count = 0
    while (end < length && count < maxCharacters) {
        end = graphemeEnd(end)
        count++
    }
    while (end > 0 && endsInHalfPair(end)) end--
    return substring(0, end)
}

private const val ZWNJ = 0x200C
private const val ZWJ = 0x200D

private fun String.graphemeEnd(start: Int): Int {
    val first = codePointAt(start)
    var end = start + width(first)
    if (first == '\r'.code && end < length && this[end] == '\n') return end + 1
    if (first < 0x20) return end
    if (isRegionalIndicator(first) && end < length && isRegionalIndicator(codePointAt(end))) end += 2

    val isEmoji = isPictographic(first)
    var previous = first
    // Holds from a virama to the consonant it joins.
    var isConjunct = false
    while (end < length) {
        val next = codePointAt(end)
        val joins = extends(next) ||
            (isEmoji && previous == ZWJ && isPictographic(next)) ||
            (isConjunct && isSameScriptLetter(first, next)) ||
            (isLeadJamo(previous) && (isLeadJamo(next) || next in 0xAC00..0xD7A3))
        if (!joins) break
        isConjunct = isVirama(next) || (isConjunct && next != ZWNJ && extends(next))
        previous = next
        end += width(next)
    }
    return end
}

private fun String.codePointAt(index: Int): Int {
    val high = this[index]
    if (!high.isHighSurrogate() || index + 1 >= length || !this[index + 1].isLowSurrogate()) return high.code
    return 0x10000 + ((high.code - 0xD800) shl 10) + (this[index + 1].code - 0xDC00)
}

private fun width(codePoint: Int) = if (codePoint > 0xFFFF) 2 else 1

private fun String.endsInHalfPair(end: Int): Boolean {
    val last = this[end - 1]
    return last.isHighSurrogate() || (last.isLowSurrogate() && (end < 2 || !this[end - 2].isHighSurrogate()))
}

private fun isRegionalIndicator(codePoint: Int) = codePoint in 0x1F1E6..0x1F1FF

private fun isPictographic(codePoint: Int) = codePoint in 0x1F000..0x1FAFF || codePoint in 0x2190..0x2BFF

private fun extends(codePoint: Int): Boolean = when (codePoint) {
    ZWNJ, ZWJ -> true
    // Thai and Lao AM are letters to Unicode, but belong to the consonant before them.
    0x0E33, 0x0EB3 -> true
    0xFF9E, 0xFF9F -> true
    // Vowel and final jamo.
    in 0x1160..0x11FF, in 0xD7B0..0xD7FB -> true
    // Skin tones, the tags of a flag like Scotland's, variation selectors.
    in 0x1F3FB..0x1F3FF, in 0xE0020..0xE007F, in 0xE0100..0xE01EF -> true
    in 0x0300..0xFFFF -> when (codePoint.toChar().category) {
        CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK -> true
        else -> false
    }
    else -> false
}

private fun isLeadJamo(codePoint: Int) = codePoint in 0x1100..0x115F || codePoint in 0xA960..0xA97C

/** Devanagari, Bengali, Gujarati, Oriya, Telugu and Malayalam: where a virama joins the next consonant to its character. */
private fun isVirama(codePoint: Int) = when (codePoint) {
    0x094D, 0x09CD, 0x0ACD, 0x0B4D, 0x0C4D, 0x0D4D -> true
    else -> false
}

private fun isSameScriptLetter(first: Int, next: Int) =
    next in 0x0900..0x0D7F && first / 0x80 == next / 0x80 && next.toChar().category == CharCategory.OTHER_LETTER
