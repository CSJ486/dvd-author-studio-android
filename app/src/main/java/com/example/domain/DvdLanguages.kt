package com.example.domain

import java.util.Locale

data class DvdLanguageOption(
    val code: String,
    val displayName: String
) {
    override fun toString(): String =
        if (code.isEmpty()) displayName else "$displayName ($code)"
}

/**
 * Valid ISO 639-1 2-letter lowercase language codes supported by dvdauthor XML
 * (`<audio lang="xx"/>`, `<subpicture lang="xx"/>`) plus empty string for "None".
 */
object DvdLanguages {

    val COMMON_LANGUAGES: List<DvdLanguageOption> = listOf(
        DvdLanguageOption("en", "English"),
        DvdLanguageOption("id", "Indonesian"),
        DvdLanguageOption("ja", "Japanese"),
        DvdLanguageOption("zh", "Chinese"),
        DvdLanguageOption("ko", "Korean"),
        DvdLanguageOption("fr", "French"),
        DvdLanguageOption("de", "German"),
        DvdLanguageOption("es", "Spanish"),
        DvdLanguageOption("it", "Italian"),
        DvdLanguageOption("pt", "Portuguese"),
        DvdLanguageOption("ru", "Russian"),
        DvdLanguageOption("ar", "Arabic"),
        DvdLanguageOption("hi", "Hindi"),
        DvdLanguageOption("nl", "Dutch"),
        DvdLanguageOption("th", "Thai"),
        DvdLanguageOption("vi", "Vietnamese"),
        DvdLanguageOption("", "None (No Language Selected)")
    )

    private val ISO_2_REGEX = Regex("^[a-z]{2}$")

    // Common ISO 639-2/B & 639-2/T 3-letter codes returned by FFprobe mapped to DVD ISO 639-1 2-letter codes
    private val ISO3_TO_ISO2: Map<String, String> = mapOf(
        "eng" to "en", "ind" to "id", "jpn" to "ja", "zho" to "zh", "chi" to "zh",
        "kor" to "ko", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
        "spa" to "es", "ita" to "it", "por" to "pt", "rus" to "ru", "ara" to "ar",
        "hin" to "hi", "nld" to "nl", "dut" to "nl", "tha" to "th", "vie" to "vi",
        "pol" to "pl", "tur" to "tr", "swe" to "sv", "nor" to "no", "dan" to "da",
        "fin" to "fi", "ces" to "cs", "cze" to "cs", "hun" to "hu", "ron" to "ro",
        "rum" to "ro", "ell" to "el", "gre" to "el", "heb" to "he", "ukr" to "uk",
        "msa" to "ms", "may" to "ms", "tgl" to "tl", "fil" to "tl", "und" to ""
    )

    fun normalizeCode(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (cleaned.isEmpty() || cleaned == "none" || cleaned == "und" || cleaned == "unknown") return ""
        if (ISO_2_REGEX.matches(cleaned)) return cleaned
        return ISO3_TO_ISO2[cleaned] ?: ""
    }

    fun isValidCode(code: String): Boolean = code.isEmpty() || ISO_2_REGEX.matches(code.lowercase(Locale.US))

    fun displayNameFor(code: String): String {
        val norm = normalizeCode(code)
        if (norm.isEmpty()) return "None"
        return COMMON_LANGUAGES.firstOrNull { it.code == norm }?.displayName ?: norm.uppercase(Locale.US)
    }

    fun indexOfCode(code: String): Int {
        val norm = normalizeCode(code)
        return COMMON_LANGUAGES.indexOfFirst { it.code == norm }.takeIf { it >= 0 } ?: 0
    }

    fun labelsForSpinner(): List<String> = COMMON_LANGUAGES.map { it.toString() }
}
