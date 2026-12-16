package wzto.ng.m3u8dl

import android.content.ClipboardManager
import android.content.Context

internal data class ClipboardImportResult(
    val url: String?,
    val headers: String?
)

private val URL_PATTERN = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
private val HEADER_LINE_PATTERN = Regex("""^[A-Za-z0-9-]+:\s*\S.*$""")
private val TRAILING_PUNCTUATION = charArrayOf(
    '.', ',', ';', ')', ']', '}', '。', '，', '；', '）', '】', '》'
)

internal fun readClipboardText(context: Context): String? {
    return try {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        clip.getItemAt(0).coerceToText(context)?.toString()
    } catch (e: Exception) {
        null
    }
}

internal fun parseClipboardText(text: String): ClipboardImportResult {
    val lines = text.lines()
    val headerLines = lines.map { it.trim() }
        .filter { isHeaderLine(it) }
        .distinct()
    val nonHeaderLines = lines.filter { !isHeaderLine(it.trim()) }
    var urls = extractUrls(nonHeaderLines)
    if (urls.isEmpty()) urls = extractUrls(lines)
    val chosenUrl = urls.firstOrNull { it.contains("m3u8", ignoreCase = true) } ?: urls.firstOrNull()
    val headerText = if (headerLines.isNotEmpty()) headerLines.joinToString("\n") else null
    return ClipboardImportResult(chosenUrl, headerText)
}

private fun isHeaderLine(line: String): Boolean {
    if (line.startsWith("http://", ignoreCase = true) || line.startsWith("https://", ignoreCase = true)) {
        return false
    }
    return HEADER_LINE_PATTERN.matches(line)
}

private fun extractUrls(lines: List<String>): List<String> {
    return lines.flatMap { line ->
        URL_PATTERN.findAll(line).map { match ->
            match.value.trimEnd(*TRAILING_PUNCTUATION)
        }.toList()
    }.filter { it.length > "https://".length }
}
