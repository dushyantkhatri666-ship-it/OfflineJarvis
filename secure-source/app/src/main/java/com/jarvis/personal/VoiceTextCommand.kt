package com.jarvis.personal

import java.util.Locale

/**
 * Extract only the text payload from spoken type/write commands.
 * Prefixes are removed only at the beginning and command verbs only at the end,
 * so ordinary words inside the user's text are preserved.
 */
internal object VoiceTextCommand {
    fun isCommand(raw: String): Boolean {
        var s = raw.trim().lowercase(Locale.ROOT)
        s = s.replace(Regex("^(jarvis|जार्विस|please|कृपया)[, :]+"), "")
            .replace(Regex("^(can you|could you)\\s+"), "")
        return listOf("लिखो ", "लिख दो ", "टाइप ", "टाइप करो ", "type ", "write ")
            .any { s.startsWith(it) } ||
            ((s.startsWith("इसमें ") || s.startsWith("इस मे ") ||
              s.startsWith("इस बॉक्स में ") || s.startsWith("इस बॉक्स मे ") ||
              s.startsWith("यहाँ ") || s.startsWith("यहां ")) &&
             listOf("लिखो", "लिख दो", "टाइप", "टाइप करो", "टाइप कर", "type").any { s.endsWith(it) })
    }

    fun extract(raw: String): String {
        var value = raw.trim()
        value = value.replace(Regex("^[,;:.!?\\s]+"), "")
        val prefixes = listOf(
            "jarvis", "जार्विस", "please", "कृपया", "can you", "could you",
            "इस बॉक्स में", "इस बॉक्स मे", "इसमें", "इस मे", "यहाँ", "यहां",
            "टाइप करके", "टाइप कर के", "टाइप करो", "टाइप कर", "टाइप",
            "लिखकर", "लिख कर", "लिख दो", "लिखो",
            "type this in the box", "type in the box", "type in this box",
            "type this", "type", "write this in the box", "write in the box",
            "write this", "write"
        ).sortedByDescending { it.length }
        var changed = true
        while (changed) {
            changed = false
            val lower = value.lowercase(Locale.ROOT)
            val prefix = prefixes.firstOrNull { lower.startsWith(it) &&
                (lower.length == it.length || lower[it.length].isWhitespace() || lower[it.length] in ",:") }
            if (prefix != null) {
                value = value.substring(prefix.length).trimStart(' ', ',', ':', '-', '।')
                changed = true
            }
        }
        val suffixes = listOf("लिख देना", "लिख दीजिए", "लिख दो", "लिखो", "टाइप करो", "टाइप कर", "टाइप", "type it", "please")
            .sortedByDescending { it.length }
        changed = true
        while (changed) {
            changed = false
            val lower = value.lowercase(Locale.ROOT)
            val suffix = suffixes.firstOrNull { lower.endsWith(it) &&
                (lower.length == it.length || lower[lower.length - it.length - 1].isWhitespace()) }
            if (suffix != null) {
                value = value.dropLast(suffix.length).trimEnd(' ', ',', ':', '-', '।')
                changed = true
            }
        }
        return value.trim().take(500)
    }
}
