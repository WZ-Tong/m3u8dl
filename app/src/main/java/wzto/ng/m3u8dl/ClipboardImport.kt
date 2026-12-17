package wzto.ng.m3u8dl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

internal data class ClipboardImportResult(
    val url: String? = null,
    val headers: String? = null,
    val fileName: String? = null,
    val manualKey: String? = null,
    val manualIv: String? = null
)

internal data class ClipboardReadResult(
    val items: List<String> = emptyList(),
    val error: String? = null
)

private data class ParsedClipboardItem(
    val urls: List<String> = emptyList(),
    val headers: List<String> = emptyList(),
    val fileName: String? = null,
    val manualKey: String? = null,
    val manualIv: String? = null,
    val tokens: List<String> = emptyList()
)

private enum class LabeledField { URL, HEADERS, FILE_NAME, KEY, IV }

private val URL_PATTERN = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
private val HREF_PATTERN = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val HEADER_LINE_PATTERN = Regex("""^[!#${'$'}%&'*+.^_`|~0-9A-Za-z-]+:\s*\S.*""")
private val INVISIBLE_CHARS = Regex("""[\u200B-\u200F\u202A-\u202E\u2060\uFEFF]""")
private val HTML_BREAK_PATTERN = Regex("""(?i)<(?:br|/p|/div|/li|/tr)[^>]*>""")
private val HTML_TAG_PATTERN = Regex("""</?[A-Za-z][A-Za-z0-9]*(?=[\s/>])[^>]*>""")
private val HEX_SECRET_PATTERN = Regex("""^(?:0[xX])?[0-9a-fA-F]{32}$""")
private val BASE64_SECRET_PATTERN = Regex("""^[A-Za-z0-9+/_-]{22}={0,2}$""")
private val DATA_URI_SECRET_PATTERN = Regex("""^data:\S+$""", RegexOption.IGNORE_CASE)
private val FILE_NAME_PATTERN = Regex("""^[^\\/:*?"<>|\r\n]{1,80}\.(?:mp4|m4v|ts|mkv|mov|m4s|m3u8)$""", RegexOption.IGNORE_CASE)
private val LABELED_URL_PATTERN = Regex("""^(?:url|link|链接|地址)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)
private val LABELED_HEADERS_PATTERN = Regex("""^(?:headers?|请求头)\s*[:：]\s*(.*)$""", RegexOption.IGNORE_CASE)
private val LABELED_FILE_NAME_PATTERN = Regex("""^(?:file(?:name)?|文件名)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)
private val LABELED_KEY_PATTERN = Regex("""^(?:key|密钥|手动密钥|手动\s*key)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)
private val LABELED_IV_PATTERN = Regex("""^(?:iv|手动\s*iv)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE)
private val TRAILING_PUNCTUATION = charArrayOf(
    '.', ',', ';', ')', ']', '}', '。', '，', '；', '）', '】', '》'
)

internal fun readClipboard(context: Context): ClipboardReadResult {
    val manager = try {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    } catch (e: Exception) {
        null
    } ?: return ClipboardReadResult(error = "无法访问系统剪贴板服务")

    val hasClip = try {
        manager.hasPrimaryClip()
    } catch (e: Exception) {
        false
    }
    val clip = try {
        manager.primaryClip
    } catch (e: SecurityException) {
        return ClipboardReadResult(
            error = "系统拒绝了剪贴板读取权限，请在系统设置中允许本应用读取剪贴板"
        )
    } catch (e: Exception) {
        return ClipboardReadResult(error = "读取剪贴板失败：${e.javaClass.simpleName}")
    } ?: return ClipboardReadResult(
        error = if (hasClip) {
            "系统未返回剪贴板内容（可能未获得输入焦点），请重试或长按输入框手动粘贴"
        } else {
            "剪贴板为空，或系统未允许本应用读取剪贴板；请检查系统权限，或长按输入框手动粘贴"
        }
    )

    val itemCount = try {
        clip.itemCount
    } catch (e: Exception) {
        0
    }
    if (itemCount <= 0) {
        return ClipboardReadResult(error = "剪贴板为空")
    }
    val items = mutableListOf<String>()
    var index = 0
    while (index < itemCount) {
        val item = try {
            clip.getItemAt(index)
        } catch (e: Exception) {
            break
        }
        index++
        val text = try {
            extractItemText(context, item)
        } catch (e: Exception) {
            null
        }
        if (text.isNullOrBlank()) continue
        val normalized = normalizeClipboardText(text)
        if (normalized.isNotBlank()) items += normalized
    }
    if (items.isEmpty()) {
        val mimeTypes = try {
            (0 until clip.description.mimeTypeCount)
                .mapNotNull { clip.description.getMimeType(it) }
                .distinct()
                .joinToString(", ")
        } catch (e: Exception) {
            ""
        }
        return ClipboardReadResult(
            error = if (mimeTypes.isNotEmpty()) {
                "剪贴板内容不含文本（$mimeTypes），无法导入"
            } else {
                "剪贴板内容不含可导入的文本"
            }
        )
    }
    return ClipboardReadResult(items = items)
}

private fun extractItemText(context: Context, item: ClipData.Item?): String? {
    if (item == null) return null
    item.text?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
    item.htmlText?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
    val uri = item.uri
    if (uri != null && (uri.scheme == "http" || uri.scheme == "https")) {
        return uri.toString()
    }
    return try {
        item.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }
}

private fun normalizeClipboardText(text: String): String {
    return text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace('\u00A0', ' ')
        .replace('\u3000', ' ')
        .replace(INVISIBLE_CHARS, "")
        .replace("\\/", "/")
        .trim()
}

internal fun parseClipboardText(text: String): ClipboardImportResult =
    parseClipboardItems(listOf(text))

internal fun parseClipboardItems(items: List<String>): ClipboardImportResult {
    val urls = mutableListOf<String>()
    val headerLines = LinkedHashSet<String>()
    val tokens = mutableListOf<String>()
    var fileName: String? = null
    var manualKey: String? = null
    var manualIv: String? = null

    for (rawItem in items) {
        val parsed = parseClipboardItem(rawItem)
        urls += parsed.urls
        headerLines += parsed.headers
        if (fileName == null) fileName = parsed.fileName
        if (manualKey == null) manualKey = parsed.manualKey
        if (manualIv == null) manualIv = parsed.manualIv
        tokens += parsed.tokens
    }
    for (token in tokens) {
        when {
            manualKey == null -> manualKey = token
            manualIv == null -> manualIv = token
            else -> Unit
        }
    }
    val chosenUrl = urls.firstOrNull { it.contains("m3u8", ignoreCase = true) } ?: urls.firstOrNull()
    return ClipboardImportResult(
        url = chosenUrl,
        headers = headerLines.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        fileName = fileName,
        manualKey = manualKey,
        manualIv = manualIv
    )
}

private fun parseClipboardItem(rawItem: String): ParsedClipboardItem {
    val normalized = normalizeClipboardText(rawItem)
    if (normalized.isBlank()) return ParsedClipboardItem()
    val hasHtml = HTML_TAG_PATTERN.containsMatchIn(normalized)
    val plainText = if (hasHtml) htmlToText(normalized) else normalized
    val trimmedLines = plainText.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (isWholeHeaderBlock(trimmedLines)) {
        return ParsedClipboardItem(headers = listOf(plainText.trim()))
    }

    val urls = mutableListOf<String>()
    val headers = mutableListOf<String>()
    val tokens = mutableListOf<String>()
    val leftover = mutableListOf<String>()
    var fileName: String? = null
    var manualKey: String? = null
    var manualIv: String? = null

    for (line in plainText.lines()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        val labeled = parseLabeledLine(trimmed)
        if (labeled != null) {
            val (field, value) = labeled
            val cleanValue = value.trim().trim('"', '\'')
            when (field) {
                LabeledField.URL -> {
                    val url = extractFirstUrl(cleanValue)
                    if (url != null) urls += url else if (cleanValue.isNotBlank()) leftover += cleanValue
                }
                LabeledField.HEADERS -> if (cleanValue.isNotBlank()) {
                    if (isHeaderLine(cleanValue)) headers += cleanValue else leftover += cleanValue
                }
                LabeledField.FILE_NAME -> if (cleanValue.isNotBlank()) fileName = cleanValue
                LabeledField.KEY -> if (cleanValue.isNotBlank()) manualKey = cleanValue
                LabeledField.IV -> if (cleanValue.isNotBlank()) manualIv = cleanValue
            }
            continue
        }
        if (looksLikeSecret(trimmed)) {
            tokens += trimmed.trim('"', '\'')
        } else if (isHeaderLine(trimmed)) {
            headers += trimmed
        } else {
            leftover += trimmed
        }
    }

    for (line in leftover) {
        val found = extractUrls(listOf(line))
        if (found.isNotEmpty()) {
            urls += found
            continue
        }
        if (looksLikeSecret(line)) {
            tokens += line.trim('"', '\'')
            continue
        }
        if (fileName == null && FILE_NAME_PATTERN.matches(line)) {
            fileName = line
        }
    }
    if (hasHtml) {
        val hrefUrls = HREF_PATTERN.findAll(normalized)
            .map { decodeHtmlEntities(it.groupValues[1]) }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .toList()
        if (urls.isEmpty()) urls += hrefUrls
    }
    return ParsedClipboardItem(
        urls = urls.distinct(),
        headers = headers,
        fileName = fileName,
        manualKey = manualKey,
        manualIv = manualIv,
        tokens = tokens
    )
}

private fun isWholeHeaderBlock(lines: List<String>): Boolean {
    if (lines.isEmpty() || !lines.all { isHeaderLine(it) }) return false
    if (lines.size == 1 && parseLabeledLine(lines[0]) != null) return false
    return lines.none { line ->
        LABELED_URL_PATTERN.matches(line) ||
            LABELED_HEADERS_PATTERN.matches(line) ||
            LABELED_FILE_NAME_PATTERN.matches(line) ||
            LABELED_IV_PATTERN.matches(line)
    }
}

private fun parseLabeledLine(line: String): Pair<LabeledField, String>? {
    LABELED_URL_PATTERN.matchEntire(line)?.let { return LabeledField.URL to it.groupValues[1] }
    LABELED_HEADERS_PATTERN.matchEntire(line)?.let { return LabeledField.HEADERS to it.groupValues[1] }
    LABELED_FILE_NAME_PATTERN.matchEntire(line)?.let { return LabeledField.FILE_NAME to it.groupValues[1] }
    LABELED_KEY_PATTERN.matchEntire(line)?.let { return LabeledField.KEY to it.groupValues[1] }
    LABELED_IV_PATTERN.matchEntire(line)?.let { return LabeledField.IV to it.groupValues[1] }
    return null
}

private fun looksLikeSecret(value: String): Boolean {
    val text = value.trim().trim('"', '\'')
    return HEX_SECRET_PATTERN.matches(text) ||
        BASE64_SECRET_PATTERN.matches(text) ||
        DATA_URI_SECRET_PATTERN.matches(text)
}

private fun htmlToText(html: String): String {
    return decodeHtmlEntities(
        html.replace(HTML_BREAK_PATTERN, "\n").replace(HTML_TAG_PATTERN, " ")
    )
}

private fun decodeHtmlEntities(text: String): String {
    var result = text
    repeat(2) {
        result = result
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&#38;", "&")
            .replace("&#x26;", "&", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'")
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
    }
    return result
}

private fun isHeaderLine(line: String): Boolean {
    if (line.startsWith("http://", ignoreCase = true) || line.startsWith("https://", ignoreCase = true)) {
        return false
    }
    return HEADER_LINE_PATTERN.matches(line)
}

private fun extractFirstUrl(text: String): String? {
    val match = URL_PATTERN.find(text) ?: return null
    return decodeHtmlEntities(match.value)
        .trimEnd(*TRAILING_PUNCTUATION)
        .takeIf { it.length > "https://".length }
}

private fun extractUrls(lines: List<String>): List<String> {
    return lines.flatMap { line ->
        URL_PATTERN.findAll(line).map { match ->
            decodeHtmlEntities(match.value).trimEnd(*TRAILING_PUNCTUATION)
        }.toList()
    }.filter { it.length > "https://".length }
}
