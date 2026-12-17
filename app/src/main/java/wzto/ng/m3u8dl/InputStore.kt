package wzto.ng.m3u8dl

import android.content.SharedPreferences

internal const val PREFS_NAME = "m3u8dl_inputs"
internal const val RESUME_PREFIX = "resume_"
private const val KEY_URL = "url"
private const val KEY_HEADERS = "headers"
private const val KEY_FILE_NAME = "file_name"
private const val KEY_MANUAL_KEY = "manual_key"
private const val KEY_MANUAL_IV = "manual_iv"
private const val KEY_THREADS = "threads"
private const val LEGACY_KEY_THREAD_INDEX = "thread_index"
private const val KEY_REQUEST_INTERVAL_MS = "request_interval_ms"
private const val KEY_PENDING = "pending"
private val LEGACY_THREAD_VALUES = intArrayOf(0, 1, 2, 4, 6, 8, 12, 16)

internal const val DEFAULT_THREADS = 1

internal data class SavedInputs(
    val url: String = "",
    val headers: String = "",
    val fileName: String = "",
    val manualKey: String = "",
    val manualIv: String = "",
    val threads: Int = DEFAULT_THREADS,
    val requestIntervalMs: Int = 0
)

internal fun SharedPreferences.saveInputs(inputs: SavedInputs) {
    edit()
        .putString(KEY_URL, inputs.url)
        .putString(KEY_HEADERS, inputs.headers)
        .putString(KEY_FILE_NAME, inputs.fileName)
        .putString(KEY_MANUAL_KEY, inputs.manualKey)
        .putString(KEY_MANUAL_IV, inputs.manualIv)
        .putInt(KEY_THREADS, inputs.threads)
        .putInt(KEY_REQUEST_INTERVAL_MS, inputs.requestIntervalMs)
        .apply()
}

internal fun SharedPreferences.saveSettings(threads: Int, requestIntervalMs: Int) {
    edit()
        .putInt(KEY_THREADS, threads)
        .putInt(KEY_REQUEST_INTERVAL_MS, requestIntervalMs)
        .apply()
}

internal fun SharedPreferences.loadSettings(): SavedInputs = SavedInputs(
    threads = loadThreads(""),
    requestIntervalMs = getInt(KEY_REQUEST_INTERVAL_MS, 0).coerceIn(0, 10000)
)

internal fun SharedPreferences.saveResume(inputs: SavedInputs) {
    edit()
        .putString(RESUME_PREFIX + KEY_URL, inputs.url)
        .putString(RESUME_PREFIX + KEY_HEADERS, inputs.headers)
        .putString(RESUME_PREFIX + KEY_FILE_NAME, inputs.fileName)
        .putString(RESUME_PREFIX + KEY_MANUAL_KEY, inputs.manualKey)
        .putString(RESUME_PREFIX + KEY_MANUAL_IV, inputs.manualIv)
        .putInt(RESUME_PREFIX + KEY_THREADS, inputs.threads)
        .putInt(RESUME_PREFIX + KEY_REQUEST_INTERVAL_MS, inputs.requestIntervalMs)
        .putBoolean(KEY_PENDING, true)
        .apply()
}

internal fun SharedPreferences.loadInputs(prefix: String): SavedInputs = SavedInputs(
    url = getString(prefix + KEY_URL, "").orEmpty(),
    headers = getString(prefix + KEY_HEADERS, "").orEmpty(),
    fileName = getString(prefix + KEY_FILE_NAME, "").orEmpty(),
    manualKey = getString(prefix + KEY_MANUAL_KEY, "").orEmpty(),
    manualIv = getString(prefix + KEY_MANUAL_IV, "").orEmpty(),
    threads = loadThreads(prefix),
    requestIntervalMs = getInt(prefix + KEY_REQUEST_INTERVAL_MS, 0).coerceIn(0, 10000)
)

private fun SharedPreferences.loadThreads(prefix: String): Int {
    val key = prefix + KEY_THREADS
    if (contains(key)) return getInt(key, DEFAULT_THREADS)
    val legacyKey = prefix + LEGACY_KEY_THREAD_INDEX
    if (contains(legacyKey)) {
        val legacyIndex = getInt(legacyKey, 0)
        if (legacyIndex == 0) return DEFAULT_THREADS
        return LEGACY_THREAD_VALUES[legacyIndex.coerceIn(0, LEGACY_THREAD_VALUES.lastIndex)]
    }
    return DEFAULT_THREADS
}

internal fun SharedPreferences.isPending(): Boolean = getBoolean(KEY_PENDING, false)

internal fun SharedPreferences.setPending(pending: Boolean) {
    edit().putBoolean(KEY_PENDING, pending).apply()
}
