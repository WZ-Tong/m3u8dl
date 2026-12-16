package wzto.ng.m3u8dl

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object DownloadController {
    val state = mutableStateOf(UiState())
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var cancelFlag = AtomicBoolean(false)

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun isBusy(): Boolean {
        val current = state.value
        return current.running || current.parsing || current.segmentDownloadingIndex >= 0
    }

    fun refreshResumeState(context: Context) {
        if (isBusy()) return
        val summary = M3u8Downloader.pendingSummary(context.applicationContext)
        state.value = state.value.copy(
            resumable = summary != null,
            resumeSummary = summary
        )
    }

    fun loadPrevious(context: Context): SavedInputs? {
        if (isBusy()) return null
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        val resumeInputs = prefs.loadInputs(RESUME_PREFIX)
        val inputs = if (resumeInputs.url.isNotBlank()) resumeInputs else prefs.loadInputs("")
        if (inputs.url.isBlank()) {
            updateError("没有可恢复的上次记录")
            return null
        }
        if (prefs.isPending()) {
            val summary = M3u8Downloader.pendingSummary(appContext)
            val status = if (summary != null) {
                "正在恢复上次下载（已完成 $summary）…"
            } else {
                "正在恢复上次下载…"
            }
            download(appContext, inputs, status)
        } else {
            state.value = state.value.copy(status = "已加载上次配置")
        }
        return inputs
    }

    fun retryFailed(context: Context) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        if (!prefs.isPending()) {
            updateError("没有可重试的失败任务")
            return
        }
        val inputs = prefs.loadInputs(RESUME_PREFIX)
        if (inputs.url.isBlank()) {
            updateError("没有可重试的失败任务")
            return
        }
        download(appContext, inputs, "正在重试上次失败的分片…")
    }

    fun skipSegment(context: Context, index: Int) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        val current = state.value
        if (!prefs.isPending()) {
            val states = current.segmentStates.toMutableList()
            if (index !in states.indices) {
                updateError("分片序号超出范围")
                return
            }
            states[index] = M3u8Downloader.SEGMENT_SKIPPED
            postUi {
                state.value = state.value.copy(
                    status = "已标记跳过第 ${index + 1} 个分片，开始下载时将不下载",
                    isError = false,
                    isSuccess = false,
                    segmentStates = states
                )
            }
            return
        }
        try {
            M3u8Downloader.skipPendingSegment(appContext, index)
        } catch (e: Exception) {
            updateError(e.message ?: "无法跳过此分片")
            return
        }
        postUi {
            val latest = state.value
            val states = latest.segmentStates.toMutableList()
            if (index in states.indices) states[index] = M3u8Downloader.SEGMENT_SKIPPED
            state.value = latest.copy(
                status = "已跳过第 ${index + 1} 个分片，点击下载或从此分片续传继续",
                isError = false,
                isSuccess = false,
                segmentStates = states
            )
        }
    }

    fun resumeFromSegment(context: Context, index: Int) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        val current = state.value
        val matchingPending = current.resumable && current.preview != null && prefs.isPending()
        if (matchingPending) {
            try {
                M3u8Downloader.setResumePoint(appContext, index)
            } catch (e: Exception) {
                updateError(e.message ?: "无法从此分片续传")
                return
            }
            val inputs = prefs.loadInputs(RESUME_PREFIX)
            if (inputs.url.isBlank()) {
                updateError("暂无下载任务，无法从此分片续传")
                return
            }
            val status = if (index == current.progressDone) {
                "正在继续上次下载（已完成 ${current.progressDone} / ${current.progressTotal}）…"
            } else {
                "正在从第 ${index + 1} 个分片继续下载…"
            }
            download(appContext, inputs, status)
            return
        }
        val states = current.segmentStates
        if (current.preview == null || index !in states.indices) {
            updateError("请先预览分片，再长按分片开始下载")
            return
        }
        val hadCompletedRun = states.any { it == M3u8Downloader.SEGMENT_DONE }
        val newStates = states.mapIndexed { i, value ->
            when {
                i < index -> M3u8Downloader.SEGMENT_SKIPPED
                hadCompletedRun -> M3u8Downloader.SEGMENT_PENDING
                value == M3u8Downloader.SEGMENT_SKIPPED -> M3u8Downloader.SEGMENT_SKIPPED
                else -> M3u8Downloader.SEGMENT_PENDING
            }
        }
        state.value = current.copy(segmentStates = newStates)
        val inputs = prefs.loadInputs("")
        if (inputs.url.isBlank()) {
            updateError("请输入 m3u8 链接")
            return
        }
        val preSkipped = newStates.indices
            .filter { newStates[it] == M3u8Downloader.SEGMENT_SKIPPED }
            .toIntArray()
        download(
            appContext,
            inputs,
            "正在从第 ${index + 1} 个分片开始下载…",
            freshStart = prefs.isPending(),
            initialSkippedOverride = preSkipped
        )
    }

    fun downloadSingleSegment(context: Context, index: Int) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val inputs = prefs(appContext).loadInputs("")
        val link = inputs.url.trim()
        if (link.isEmpty()) {
            updateError("请输入 m3u8 链接")
            return
        }
        if (!link.startsWith("http://") && !link.startsWith("https://")) {
            updateError("链接需以 http:// 或 https:// 开头")
            return
        }
        val headerMap = try {
            M3u8Downloader.parseHeaders(inputs.headers)
        } catch (e: IllegalArgumentException) {
            updateError(e.message ?: "请求头格式错误")
            return
        }
        val keyText = inputs.manualKey.trim()
        val ivText = inputs.manualIv.trim()
        try {
            if (ivText.isNotEmpty()) M3u8Downloader.parseKeyMaterial(ivText, "手动 IV")
        } catch (e: IllegalArgumentException) {
            updateError(e.message ?: "IV 格式错误")
            return
        }
        state.value = state.value.copy(
            segmentDownloadingIndex = index,
            status = "正在下载第 ${index + 1} 个分片…",
            isError = false,
            isSuccess = false
        )
        worker.execute {
            try {
                val options = M3u8Downloader.Options().apply {
                    this.threads = inputs.threads
                    fileName = inputs.fileName.trim()
                    this.manualKey = keyText
                    this.manualIv = ivText
                    this.requestIntervalMs = inputs.requestIntervalMs.toLong()
                    cancelled = AtomicBoolean(false)
                }
                val savedName = M3u8Downloader.downloadSingleSegment(
                    appContext,
                    link,
                    headerMap,
                    options,
                    index,
                    object : M3u8Downloader.Listener {
                        override fun onStatus(message: String) {
                            postUi { state.value = state.value.copy(status = message) }
                        }

                        override fun onProgress(done: Int, total: Int) {
                        }
                    }
                )
                postUi {
                    state.value = state.value.copy(
                        segmentDownloadingIndex = -1,
                        isError = false,
                        isSuccess = false,
                        status = "已单独保存第 ${index + 1} 个分片：$savedName\n位置：Download 目录"
                    )
                }
            } catch (e: Exception) {
                val message = M3u8Downloader.friendlyError(e)
                postUi {
                    state.value = state.value.copy(
                        segmentDownloadingIndex = -1,
                        isError = true,
                        status = "下载第 ${index + 1} 个分片失败：$message"
                    )
                }
            }
        }
    }

    fun notify(message: String) {
        if (isBusy()) return
        state.value = state.value.copy(status = message, isError = false, isSuccess = false)
    }

    fun preview(context: Context, url: String, headers: String, customFileName: String) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val link = url.trim()
        if (link.isEmpty()) {
            updateError("请输入 m3u8 链接")
            return
        }
        if (!link.startsWith("http://") && !link.startsWith("https://")) {
            updateError("链接需以 http:// 或 https:// 开头")
            return
        }
        val headerMap = try {
            M3u8Downloader.parseHeaders(headers)
        } catch (e: IllegalArgumentException) {
            updateError(e.message ?: "请求头格式错误")
            return
        }
        state.value = state.value.copy(
            parsing = true,
            status = "正在解析分片…",
            isError = false,
            isSuccess = false
        )
        worker.execute {
            try {
                val preview = M3u8Downloader.preview(
                    link,
                    headerMap,
                    M3u8Downloader.Options().apply { fileName = customFileName.trim() },
                    object : M3u8Downloader.Listener {
                        override fun onStatus(message: String) {
                            postUi { state.value = state.value.copy(status = message) }
                        }

                        override fun onProgress(done: Int, total: Int) {
                        }
                    }
                )
                postUi {
                    val pending = M3u8Downloader.pendingInfo(appContext)
                    val matching = pending != null && pending.url == link &&
                        pending.totalSegments == preview.segmentCount
                    if (matching) {
                        val skipped = pending!!.skipped.toSet()
                        val written = pending.writtenSegments.coerceIn(0, preview.segmentCount)
                        val states = List(preview.segmentCount) { index ->
                            when {
                                index >= written -> M3u8Downloader.SEGMENT_PENDING
                                skipped.contains(index) -> M3u8Downloader.SEGMENT_SKIPPED
                                else -> M3u8Downloader.SEGMENT_DONE
                            }
                        }
                        state.value = UiState(
                            status = "检测到已保存进度（已完成 $written / ${preview.segmentCount}），长按分片可继续下载",
                            preview = toPreviewUi(preview, link),
                            segmentStates = states,
                            progressDone = written,
                            progressTotal = preview.segmentCount,
                            resumable = true,
                            resumeSummary = pending.writtenSegments.toString() + " / " + pending.totalSegments
                        )
                    } else {
                        state.value = UiState(
                            status = "解析完成，长按分片可从此续传或选择跳过",
                            preview = toPreviewUi(preview, link),
                            segmentStates = List(preview.segmentCount) { M3u8Downloader.SEGMENT_PENDING }
                        )
                    }
                }
            } catch (e: Exception) {
                val message = M3u8Downloader.friendlyError(e)
                postUi {
                    state.value = state.value.copy(
                        parsing = false,
                        status = "解析失败：$message",
                        isError = true,
                        isSuccess = false
                    )
                }
            }
        }
    }

    fun download(
        context: Context,
        inputs: SavedInputs,
        initialStatus: String = "准备下载…",
        freshStart: Boolean = false,
        initialSkippedOverride: IntArray? = null
    ) {
        if (isBusy()) return
        val appContext = context.applicationContext
        val link = inputs.url.trim()
        if (link.isEmpty()) {
            updateError("请输入 m3u8 链接")
            return
        }
        if (!link.startsWith("http://") && !link.startsWith("https://")) {
            updateError("链接需以 http:// 或 https:// 开头")
            return
        }
        val headerMap = try {
            M3u8Downloader.parseHeaders(inputs.headers)
        } catch (e: IllegalArgumentException) {
            updateError(e.message ?: "请求头格式错误")
            return
        }
        val keyText = inputs.manualKey.trim()
        val ivText = inputs.manualIv.trim()
        try {
            if (ivText.isNotEmpty()) M3u8Downloader.parseKeyMaterial(ivText, "手动 IV")
        } catch (e: IllegalArgumentException) {
            updateError(e.message ?: "IV 格式错误")
            return
        }

        val snapshot = inputs.copy(
            url = inputs.url,
            fileName = inputs.fileName,
            manualKey = inputs.manualKey,
            manualIv = inputs.manualIv,
            threads = if (inputs.threads >= 0) inputs.threads else DEFAULT_THREADS,
            requestIntervalMs = inputs.requestIntervalMs.coerceIn(0, 10000)
        )
        val prefs = prefs(appContext)
        val hadPending = prefs.isPending()
        prefs.saveInputs(snapshot)
        prefs.saveResume(snapshot)

        val flag = AtomicBoolean(false)
        cancelFlag = flag
        val preSkipped = initialSkippedOverride ?: intArrayOf()
        state.value = state.value.copy(
            running = true,
            parsing = false,
            segmentDownloadingIndex = -1,
            resumable = false,
            resumeSummary = null,
            status = initialStatus,
            progressDone = 0,
            progressTotal = 0,
            segmentStates = if (freshStart && hadPending && initialSkippedOverride == null) {
                state.value.segmentStates.map { M3u8Downloader.SEGMENT_PENDING }
            } else {
                state.value.segmentStates
            },
            isError = false,
            isSuccess = false
        )
        worker.execute {
            try {
                val options = M3u8Downloader.Options().apply {
                    this.threads = snapshot.threads
                    fileName = snapshot.fileName.trim()
                    this.manualKey = keyText
                    this.manualIv = ivText
                    this.requestIntervalMs = snapshot.requestIntervalMs.toLong()
                    initialSkipped = preSkipped
                    forceRestart = freshStart
                    cancelled = flag
                }
                val result = M3u8Downloader.download(
                    appContext,
                    link,
                    headerMap,
                    options,
                    object : M3u8Downloader.Listener {
                        override fun onStatus(message: String) {
                            postUi { state.value = state.value.copy(status = message) }
                        }

                        override fun onPreview(preview: M3u8Downloader.Preview) {
                            postUi {
                                state.value = state.value.copy(
                                    preview = toPreviewUi(preview, link),
                                    progressTotal = preview.segmentCount
                                )
                            }
                        }

                        override fun onProgress(done: Int, total: Int) {
                            postUi {
                                val current = state.value
                                val states = syncDoneStates(current.segmentStates, total, done)
                                state.value = current.copy(
                                    status = "下载中…",
                                    progressDone = done,
                                    progressTotal = total,
                                    segmentStates = states
                                )
                            }
                        }

                        override fun onSegmentsReady(total: Int) {
                            postUi {
                                val current = state.value
                                val states = if (current.segmentStates.size == total) {
                                    current.segmentStates
                                } else {
                                    List(total) { M3u8Downloader.SEGMENT_PENDING }
                                }
                                state.value = current.copy(
                                    progressTotal = total,
                                    segmentStates = states
                                )
                            }
                        }

                        override fun onSegmentState(index: Int, segmentState: Int) {
                            postUi {
                                val current = state.value
                                val states = current.segmentStates.toMutableList()
                                if (index in states.indices) {
                                    states[index] = segmentState
                                    state.value = current.copy(segmentStates = states)
                                }
                            }
                        }
                    }
                )
                postUi {
                    prefs.setPending(false)
                    val previous = state.value
                    val skippedCount = previous.segmentStates.count {
                        it == M3u8Downloader.SEGMENT_SKIPPED
                    }
                    val finalStates = List(result.segmentCount) { index ->
                        if (previous.segmentStates.getOrNull(index) == M3u8Downloader.SEGMENT_SKIPPED) {
                            M3u8Downloader.SEGMENT_SKIPPED
                        } else {
                            M3u8Downloader.SEGMENT_DONE
                        }
                    }
                    val summary = buildString {
                        append("下载完成：").append(result.savedName).append('\n')
                        append("共 ").append(result.segmentCount).append(" 个分片 · ")
                        append(result.container)
                        if (result.encrypted) append(" · AES-128")
                        append(" · ").append(result.threads).append(" 线程")
                        if (skippedCount > 0) append(" · 跳过 ").append(skippedCount).append(" 个")
                        append("\n已保存到 Download 目录")
                        if (skippedCount > 0) {
                            append("；长按橙色分片可恢复并重新下载")
                        }
                    }
                    state.value = previous.copy(
                        running = false,
                        isSuccess = true,
                        isError = false,
                        resumable = false,
                        resumeSummary = null,
                        status = summary,
                        progressDone = result.segmentCount,
                        progressTotal = result.segmentCount,
                        segmentStates = finalStates
                    )
                }
            } catch (e: Exception) {
                val message = M3u8Downloader.friendlyError(e)
                val cancelled = flag.get()
                val pendingSummary = M3u8Downloader.pendingSummary(appContext)
                postUi {
                    val current = state.value
                    val cleanedStates = if (cancelled) {
                        current.segmentStates.map { stateValue ->
                            if (stateValue == M3u8Downloader.SEGMENT_DOWNLOADING) {
                                M3u8Downloader.SEGMENT_PENDING
                            } else {
                                stateValue
                            }
                        }
                    } else {
                        current.segmentStates
                    }
                    val status = if (cancelled) {
                        val done = current.progressDone
                        val total = current.progressTotal
                        val progressText = if (total > 0) "（已完成 $done / $total）" else ""
                        "已暂停$progressText，长按进度分片选择“继续下载”可继续传输"
                    } else {
                        val done = current.progressDone
                        val total = current.progressTotal
                        val progressText = if (total > 0) "（已完成 $done / $total）" else ""
                        "下载失败$progressText：$message\n可长按分片选择继续下载，或点击红色分片重试"
                    }
                    state.value = current.copy(
                        running = false,
                        isError = !cancelled,
                        isSuccess = false,
                        resumable = pendingSummary != null,
                        resumeSummary = pendingSummary,
                        status = status,
                        segmentStates = cleanedStates
                    )
                }
            }
        }
    }

    fun pause() {
        if (!state.value.running) return
        cancelFlag.set(true)
        state.value = state.value.copy(status = "正在暂停…")
    }

    private fun toPreviewUi(preview: M3u8Downloader.Preview, sourceUrl: String): PreviewUi =
        PreviewUi(
            segmentCount = preview.segmentCount,
            durationSeconds = preview.durationSeconds,
            encrypted = preview.encrypted,
            fmp4 = preview.fmp4,
            fileName = preview.fileName,
            variantLabel = preview.variantLabel,
            sourceUrl = sourceUrl.trim(),
            segments = preview.segments.orEmpty().map { segment ->
                SegmentDetailUi(
                    url = segment.url,
                    durationSeconds = segment.durationSeconds,
                    method = segment.method,
                    keyUri = segment.keyUri,
                    iv = segment.iv,
                    rangeStart = segment.rangeStart,
                    rangeLength = segment.rangeLength,
                    mapUrl = segment.mapUrl
                )
            }
        )

    private fun syncDoneStates(states: List<Int>, total: Int, done: Int): List<Int> {
        val list = if (states.size == total) {
            states.toMutableList()
        } else {
            MutableList(total) { M3u8Downloader.SEGMENT_PENDING }
        }
        val upTo = done.coerceAtMost(list.size)
        for (i in 0 until upTo) {
            if (list[i] != M3u8Downloader.SEGMENT_DONE &&
                list[i] != M3u8Downloader.SEGMENT_SKIPPED
            ) {
                list[i] = M3u8Downloader.SEGMENT_DONE
            }
        }
        return list
    }

    private fun updateError(message: String) {
        state.value = state.value.copy(
            status = message,
            isError = true,
            isSuccess = false
        )
    }

    private fun postUi(block: () -> Unit) {
        mainHandler.post { block() }
    }
}
