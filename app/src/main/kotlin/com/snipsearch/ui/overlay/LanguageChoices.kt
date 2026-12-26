package com.snipsearch.ui.overlay

import android.icu.text.ListFormatter
import com.snipsearch.search.languageName
import java.text.Normalizer
import java.util.Locale

/** What the source or the target button of the language bar offers, as tags its provider has. */
internal class LanguageMenu(
    /** For a held button: at most [MAX_HELD], never the current choice or the language on the other side. "auto" is Detect. */
    val held: List<String>,
    /** For the list: languages found on the screen, most blocks first. Empty for a target. */
    val onScreen: List<String>,
    /** For the list: other likely languages, the likeliest first. */
    val suggested: List<String>,
)

/**
 * Ranks the languages the screen, the user and the phone point to. Nothing here reads screen text:
 * [onScreen] counts blocks by detected language, [picked] is what the user chose by hand, the latest
 * first, [system] the phone's languages and [installed] those downloaded for offline translation.
 */
internal fun languageMenu(
    from: Boolean, source: String, target: String, options: List<String>,
    onScreen: Map<String, Int>, picked: List<String>, system: List<String>, installed: List<String>,
): LanguageMenu {
    fun offered(tags: List<String>) = tags.mapNotNull { offeredTag(it, options) }.distinct()
    val screen = if (from) offered(onScreen.entries.sortedByDescending { it.value }.map { it.key }) else emptyList()
    val suggested = offered(if (from) picked + installed else picked + system + "en" + installed) - screen.toSet()
    val current = if (from) source else target
    // Translating into the only language found would change nothing.
    val other = if (from) target else if (source == "auto") onScreen.keys.singleOrNull() else source
    val held = (screen + suggested).filter { it != current && (other == null || !sameLanguage(it, other)) }
    val detect = if (from && source != "auto") listOf("auto") else emptyList()
    return LanguageMenu((detect + held).take(MAX_HELD), screen, suggested.take(MAX_SUGGESTED))
}

private const val MAX_HELD = 3
private const val MAX_SUGGESTED = 5

/** [tag] or, when the provider names its regions differently, another form of the same language. */
internal fun offeredTag(tag: String, options: List<String>): String? =
    tag.takeIf { it in options } ?: options.firstOrNull { sameLanguage(it, tag) }
        // Some services read any Chinese under one name.
        ?: tag.substringBefore('-').takeIf { it in options }

/** Simplified and Traditional Chinese count as two languages. */
internal fun sameLanguage(a: String, b: String) =
    a == b || (a.substringBefore('-') == b.substringBefore('-') && !a.startsWith("zh"))

/** A language's name split at its qualifier, as in "Chinese" and "Simplified", so each fits on a line of its own. */
internal fun languageNameParts(name: String): Pair<String, String?> =
    QUALIFIED.matchEntire(name)?.destructured?.let { (language, qualifier) -> language to qualifier } ?: (name to null)

private val QUALIFIED = Regex("(.+?)\\s*[(（](.+)[)）]")

/** Names in a sentence, such as "French and Spanish". */
internal fun languageList(tags: Collection<String>, locale: Locale = Locale.getDefault()): String =
    ListFormatter.getInstance(locale).format(tags.map { languageName(it, locale) })

/**
 * The [options] matching [query] by their name in [locale], their own name or their tag, ignoring case
 * and accents. Those that start with it come first, otherwise the order stays.
 */
internal fun findLanguages(query: String, options: List<String>, locale: Locale = Locale.getDefault()): List<String> {
    val wanted = query.plain()
    val names = options.associateWith {
        listOf(languageName(it, locale).plain(), languageName(it, Locale.forLanguageTag(it)).plain(), it.plain())
    }
    return options
        .filter { tag -> names.getValue(tag).let { (name, own, code) -> wanted in name || wanted in own || code.startsWith(wanted) } }
        .sortedByDescending { tag -> names.getValue(tag).any { it.startsWith(wanted) } }
}

private val MARKS = Regex("\\p{Mn}+")

private fun String.plain() = Normalizer.normalize(trim().lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")
