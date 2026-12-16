package wzto.ng.m3u8dl

import java.net.URI
import java.util.Locale

internal data class InputValidation(
    val urlInvalid: Boolean = false,
    val headersInvalid: Boolean = false,
    val keyInvalid: Boolean = false,
    val ivInvalid: Boolean = false,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
)

private val HEADER_TOKEN = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
private val REQUEST_LINE = Regex("(?i)^(GET|POST|HEAD|PUT|DELETE|OPTIONS|PATCH|TRACE|CONNECT)\\s+\\S+\\s+HTTP/\\S+$")
private val INVALID_FILE_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
private val TRAILING_FILE_CHARS = Regex("[.\\s]+$")
private val KNOWN_EXTENSION = Regex("(?i)\\.(m3u8|ts|mp4)$")

internal fun validateInputs(
    url: String,
    headers: String,
    fileName: String,
    manualKey: String,
    manualIv: String
): InputValidation {
    val errors = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    var urlInvalid = false
    var headersInvalid = false
    var keyInvalid = false
    var ivInvalid = false

    val trimmedUrl = url.trim()
    var urlHost: String? = null
    if (trimmedUrl.isNotEmpty()) {
        if (trimmedUrl.contains("#EXTM3U")) {
            errors.add("链接输入框似乎是播放列表内容，应填写 m3u8 地址")
            urlInvalid = true
        } else if (Regex("\\s").containsMatchIn(trimmedUrl)) {
            errors.add("链接中包含空白字符或换行，请确认只填写单条 URL")
            urlInvalid = true
        } else if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
            errors.add("链接需以 http:// 或 https:// 开头")
            urlInvalid = true
        } else {
            val uri = try {
                URI(trimmedUrl)
            } catch (e: Exception) {
                null
            }
            val host = uri?.host
            if (uri == null || host.isNullOrBlank()) {
                errors.add("链接域名或格式无效，请检查 URL 是否完整")
                urlInvalid = true
            } else {
                urlHost = host
                if (uri.scheme.equals("http", ignoreCase = true)) {
                    warnings.add("当前使用 http 明文链接，如遇失败可尝试改为 https")
                }
                if (!trimmedUrl.contains("m3u8", ignoreCase = true)) {
                    warnings.add("链接中未包含 m3u8 字样，若返回网页或 DASH 将无法下载")
                }
            }
        }
    }

    if (headers.isNotBlank()) {
        val seenNames = mutableMapOf<String, Int>()
        headers.lines().forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed
            if (line.startsWith("http://") || line.startsWith("https://")) {
                warnings.add("请求头第 $lineNo 行是链接，已忽略，不会作为请求头发送")
                return@forEachIndexed
            }
            if (line.startsWith(":") || REQUEST_LINE.matches(line)) {
                warnings.add("请求头第 $lineNo 行是 HTTP/2 伪头或请求行，已忽略")
                return@forEachIndexed
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                errors.add("请求头第 $lineNo 行格式错误（应为 名称: 值）：$line")
                headersInvalid = true
                return@forEachIndexed
            }
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (!HEADER_TOKEN.matches(name)) {
                errors.add("请求头第 $lineNo 行名称格式错误：$name")
                headersInvalid = true
                return@forEachIndexed
            }
            val lower = name.lowercase(Locale.US)
            val previous = seenNames.put(lower, lineNo)
            if (previous != null) {
                warnings.add("请求头 $name 与第 $previous 行重复")
            }
            when {
                lower == "host" -> {
                    val currentHost = urlHost
                    if (!currentHost.isNullOrEmpty() && !value.equals(currentHost, ignoreCase = true)) {
                        warnings.add("请求头 Host ($value) 与链接域名 ($currentHost) 不一致，已忽略；将按每个请求 URL 自动设置")
                    } else {
                        warnings.add("请求头 Host 将由请求 URL 自动设置，填写值会被忽略")
                    }
                }
                lower == "accept-encoding" -> {
                    warnings.add("Accept-Encoding 由系统自动处理以正常解压，手填值会被忽略")
                }
            }
        }
    }

    val trimmedKey = manualKey.trim()
    if (trimmedKey.isNotEmpty()) {
        if (trimmedKey.startsWith("data:", ignoreCase = true)) {
            if (!trimmedKey.contains(',')) {
                errors.add("data: 形式的手动密钥缺少逗号后的数据部分")
                keyInvalid = true
            }
        } else if (trimmedKey.startsWith("http://") || trimmedKey.startsWith("https://")) {
            val uri = try {
                URI(trimmedKey)
            } catch (e: Exception) {
                null
            }
            if (uri == null || uri.host.isNullOrBlank()) {
                errors.add("手动密钥链接格式无效")
                keyInvalid = true
            }
        } else {
            val looksLikeKeyMaterial = try {
                M3u8Downloader.parseKeyMaterial(trimmedKey, "手动密钥")
                true
            } catch (e: IllegalArgumentException) {
                false
            }
            if (!looksLikeKeyMaterial) {
                if (trimmedKey.contains('/') || trimmedKey.contains('.') || trimmedKey.contains('?')) {
                    warnings.add("手动密钥将按相对 m3u8 路径的链接请求，请确认地址有效")
                } else {
                    warnings.add("手动密钥格式不像链接或 16 字节 Hex/Base64，将作为相对链接请求，可能失败")
                }
            }
        }
    }

    val trimmedIv = manualIv.trim()
    if (trimmedIv.isNotEmpty()) {
        try {
            M3u8Downloader.parseKeyMaterial(trimmedIv, "手动 IV")
        } catch (e: IllegalArgumentException) {
            errors.add(e.message ?: "手动 IV 格式无效")
            ivInvalid = true
        }
    }

    val trimmedName = fileName.trim()
    if (trimmedName.isNotEmpty()) {
        if (INVALID_FILE_CHARS.containsMatchIn(trimmedName)) {
            warnings.add("文件名包含非法字符，保存时会被替换为下划线")
        }
        if (TRAILING_FILE_CHARS.containsMatchIn(trimmedName)) {
            warnings.add("文件名末尾的点或空格会被移除")
        }
        if (trimmedName.length > 80) {
            warnings.add("文件名超过 80 个字符，保存时会被截断")
        }
        if (KNOWN_EXTENSION.containsMatchIn(trimmedName)) {
            warnings.add("文件名扩展名将按实际输出容器自动确定（.ts 或 .mp4）")
        }
    }

    return InputValidation(
        urlInvalid = urlInvalid,
        headersInvalid = headersInvalid,
        keyInvalid = keyInvalid,
        ivInvalid = ivInvalid,
        errors = errors,
        warnings = warnings
    )
}
