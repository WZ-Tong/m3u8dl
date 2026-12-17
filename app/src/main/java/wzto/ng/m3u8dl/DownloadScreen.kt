package wzto.ng.m3u8dl

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun DownloadScreen(
    initialInputs: SavedInputs,
    state: UiState,
    onLoadPrevious: () -> SavedInputs?,
    onNotice: (String) -> Unit,
    onPreview: (url: String, headers: String, fileName: String) -> Unit,
    onRetryFailed: () -> Unit,
    onSkipSegment: (Int) -> Unit,
    onResumeFromSegment: (Int) -> Unit,
    onDownloadSegment: (Int) -> Unit,
    onPause: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
    }
    var url by rememberSaveable { mutableStateOf(initialInputs.url) }
    var headers by rememberSaveable { mutableStateOf(initialInputs.headers) }
    var fileName by rememberSaveable { mutableStateOf(initialInputs.fileName) }
    var manualKey by rememberSaveable { mutableStateOf(initialInputs.manualKey) }
    var manualIv by rememberSaveable { mutableStateOf(initialInputs.manualIv) }
    var selectedThreads by rememberSaveable { mutableStateOf(initialInputs.threads.coerceIn(0, 16)) }
    var requestIntervalMs by rememberSaveable { mutableStateOf(initialInputs.requestIntervalMs) }
    var contentTouched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(url, headers, fileName, manualKey, manualIv, selectedThreads, requestIntervalMs) {
        if (contentTouched) {
            prefs.saveInputs(
                SavedInputs(
                    url = url,
                    headers = headers,
                    fileName = fileName,
                    manualKey = manualKey,
                    manualIv = manualIv,
                    threads = selectedThreads,
                    requestIntervalMs = requestIntervalMs
                )
            )
        } else {
            prefs.saveSettings(selectedThreads, requestIntervalMs)
        }
    }
    val busy = state.running || state.parsing || state.segmentDownloadingIndex >= 0
    val enabled = !busy
    var detailIndex by remember { mutableStateOf<Int?>(null) }
    val validation = remember(url, headers, fileName, manualKey, manualIv) {
        validateInputs(url, headers, fileName, manualKey, manualIv)
    }
    val autoThreads = remember {
        val cores = Runtime.getRuntime().availableProcessors()
        cores.coerceIn(3, 6)
    }
    val threadSliderState = remember {
        SliderState(
            initialInputs.threads.coerceIn(0, 16).toFloat(),
            15,
            0f..16f
        )
    }
    LaunchedEffect(selectedThreads) {
        val target = selectedThreads.coerceIn(0, 16).toFloat()
        if (threadSliderState.value != target) {
            threadSliderState.value = target
        }
    }
    val applyPrevious: (SavedInputs) -> Unit = { previous ->
        url = previous.url
        headers = previous.headers
        fileName = previous.fileName
        manualKey = previous.manualKey
        manualIv = previous.manualIv
        selectedThreads = previous.threads.coerceIn(0, 16)
        requestIntervalMs = previous.requestIntervalMs
        contentTouched = true
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("M3U8 下载器") },
                navigationIcon = {
                    TopBarIconButton(
                        iconRes = R.drawable.ic_history,
                        description = "加载上次下载",
                        enabled = enabled,
                        onClick = {
                            val previous = onLoadPrevious()
                            if (previous != null) applyPrevious(previous)
                        }
                    )
                },
                actions = {
                    TopBarIconButton(
                        iconRes = R.drawable.ic_clipboard,
                        description = "从剪贴板导入",
                        enabled = enabled,
                        onClick = {
                            val clipboard = readClipboard(context)
                            if (clipboard.items.isEmpty()) {
                                onNotice(clipboard.error ?: "剪贴板为空")
                            } else {
                                val imported = parseClipboardItems(clipboard.items)
                                val fields = buildList {
                                    if (imported.url != null) add("链接")
                                    if (imported.headers != null) add("请求头")
                                    if (imported.fileName != null) add("文件名")
                                    if (imported.manualKey != null) add("密钥")
                                    if (imported.manualIv != null) add("IV")
                                }
                                if (fields.isEmpty()) {
                                    onNotice("已读取剪贴板 ${clipboard.items.size} 项，但未识别到可导入内容")
                                } else {
                                    imported.url?.let { url = it }
                                    imported.headers?.let { headers = it }
                                    imported.fileName?.let { fileName = it }
                                    imported.manualKey?.let { manualKey = it }
                                    imported.manualIv?.let { manualIv = it }
                                    contentTouched = true
                                    onNotice("已从剪贴板导入：${fields.joinToString("、")}")
                                }
                            }
                        }
                    )
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    contentTouched = true
                },
                label = { Text("m3u8 链接") },
                placeholder = { Text("https://example.com/video/index.m3u8") },
                singleLine = true,
                enabled = enabled,
                isError = validation.urlInvalid,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = headers,
                onValueChange = {
                    headers = it
                    contentTouched = true
                },
                label = { Text("请求头（每行一个）") },
                placeholder = { Text("Referer: https://example.com/\nUser-Agent: Mozilla/5.0 ...\nCookie: ...") },
                minLines = 4,
                maxLines = 8,
                enabled = enabled,
                isError = validation.headersInvalid,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = fileName,
                onValueChange = {
                    fileName = it
                    contentTouched = true
                },
                label = { Text("输出文件名（可选）") },
                placeholder = { Text("留空自动识别") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            )
            ControlSliderCard(
                title = "下载线程数",
                subtitle = "自动按 CPU 核心数在 3–6 线程间选择，且不超过分片总数",
                valueText = if (selectedThreads == 0) "自动（$autoThreads 线程）" else "$selectedThreads 线程",
                highlighted = selectedThreads != 0,
                sliderState = threadSliderState,
                enabled = enabled,
                minLabel = "自动",
                maxLabel = "16 线程",
                onValueChange = { value ->
                    selectedThreads = value.roundToInt().coerceIn(0, 16)
                }
            )
            val sliderState = remember {
                SliderState(
                    initialInputs.requestIntervalMs.toFloat(),
                    19,
                    0f..2000f
                )
            }
            LaunchedEffect(requestIntervalMs) {
                if (sliderState.value != requestIntervalMs.toFloat()) {
                    sliderState.value = requestIntervalMs.toFloat()
                }
            }
            ControlSliderCard(
                title = "请求间隔",
                subtitle = "每次请求前等待，避免触发限流",
                valueText = if (requestIntervalMs <= 0) "不限速" else "$requestIntervalMs ms",
                highlighted = requestIntervalMs > 0,
                sliderState = sliderState,
                enabled = enabled,
                minLabel = "0",
                maxLabel = "2000 ms",
                onValueChange = { value ->
                    requestIntervalMs = ((value / 100f).roundToInt() * 100).coerceIn(0, 2000)
                }
            )
            OutlinedTextField(
                value = manualKey,
                onValueChange = {
                    manualKey = it
                    contentTouched = true
                },
                label = { Text("手动密钥（可选）") },
                singleLine = true,
                enabled = enabled,
                isError = validation.keyInvalid,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = manualIv,
                onValueChange = {
                    manualIv = it
                    contentTouched = true
                },
                label = { Text("手动 IV（可选）") },
                singleLine = true,
                enabled = enabled,
                isError = validation.ivInvalid,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "解密（可选）：密钥支持链接、data: URI、16 字节 Hex 或 Base64；IV 支持 16 字节 Hex 或 Base64，留空按播放列表规则处理。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (validation.errors.isNotEmpty() || validation.warnings.isNotEmpty()) {
                ValidationCard(validation)
            }
            if (state.status.isNotEmpty() || state.preview != null || state.segmentStates.isNotEmpty()) {
                StatusCard(
                    state = state,
                    onRetryFailed = onRetryFailed,
                    onSkipSegment = onSkipSegment,
                    onResumeFromSegment = onResumeFromSegment,
                    onDownloadSegment = onDownloadSegment,
                    onShowDetails = { detailIndex = it }
                )
            }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    if (state.running) {
                        onPause()
                    } else {
                        onPreview(url, headers, fileName)
                    }
                },
                enabled = if (state.running) true else !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = if (state.running) ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ) else ButtonDefaults.buttonColors()
            ) {
                Text(
                    when {
                        state.running -> "暂停下载"
                        state.parsing -> "解析中…"
                        state.segmentDownloadingIndex >= 0 -> "处理中…"
                        else -> "预览分片"
                    }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    detailIndex?.let { index ->
        SegmentDetailDialog(
            index = index,
            segmentState = state.segmentStates.getOrNull(index) ?: M3u8Downloader.SEGMENT_PENDING,
            detail = state.preview?.segments?.getOrNull(index),
            onDismiss = { detailIndex = null }
        )
    }
}

@Composable
private fun ControlSliderCard(
    title: String,
    subtitle: String,
    valueText: String,
    highlighted: Boolean,
    sliderState: SliderState,
    enabled: Boolean,
    minLabel: String,
    maxLabel: String,
    onValueChange: (Float) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (!highlighted) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = if (!highlighted) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    }
                ) {
                    Text(
                        text = valueText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            Slider(
                state = sliderState,
                onValueChange = onValueChange,
                enabled = enabled,
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .border(3.dp, MaterialTheme.colorScheme.surface, CircleShape)
                    )
                },
                track = { slider ->
                    val fraction = slider.coercedValueAsFraction.coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(
                                    if (enabled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outline
                                )
                        )
                    }
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = minLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = maxLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TopBarIconButton(
    iconRes: Int,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val background = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 1f else 0.4f)
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .padding(horizontal = 8.dp)
            .size(40.dp)
            .clip(CircleShape)
            .background(background)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = description,
            modifier = Modifier.size(22.dp),
            tint = tint
        )
    }
}

@Composable
private fun ValidationCard(validation: InputValidation) {
    val hasErrors = validation.errors.isNotEmpty()
    val containerColor = if (hasErrors) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (hasErrors) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "输入检查",
                style = MaterialTheme.typography.labelLarge
            )
            validation.errors.forEach { message ->
                Text(
                    text = "• $message",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            validation.warnings.forEach { message ->
                Text(
                    text = "• $message",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun StatusCard(
    state: UiState,
    onRetryFailed: () -> Unit,
    onSkipSegment: (Int) -> Unit,
    onResumeFromSegment: (Int) -> Unit,
    onDownloadSegment: (Int) -> Unit,
    onShowDetails: (Int) -> Unit
) {
    val containerColor = when {
        state.isError -> MaterialTheme.colorScheme.errorContainer
        state.isSuccess -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        state.isError -> MaterialTheme.colorScheme.onErrorContainer
        state.isSuccess -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.running) {
                if (state.progressTotal > 0) {
                    LinearProgressIndicator(
                        progress = { state.progressDone.toFloat() / state.progressTotal.toFloat() },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            } else if (state.parsing || state.segmentDownloadingIndex >= 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.status.isNotEmpty()) {
                SelectionContainer {
                    Text(text = state.status, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (state.running && state.progressTotal > 0) {
                val percent = state.progressDone * 100 / state.progressTotal
                Text(
                    text = "进度 ${state.progressDone} / ${state.progressTotal} · $percent%",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            state.preview?.let { preview -> PreviewInfo(preview) }
            if (state.segmentStates.isNotEmpty()) {
                Text(
                    text = "分片 ${state.segmentStates.size}（灰=待下载 · 蓝=下载中 · 绿=完成 · 红=失败，点红格重试 · 橙=跳过；长按分片可从此续传/继续下载/看详情）",
                    style = MaterialTheme.typography.bodySmall
                )
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 46.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val actionsEnabled = !state.running && !state.parsing &&
                        state.segmentDownloadingIndex < 0
                    val processed = state.progressDone.coerceIn(0, state.segmentStates.size)
                    items(state.segmentStates.size) { index ->
                        val segmentState = state.segmentStates[index]
                        val canRetry = segmentState == M3u8Downloader.SEGMENT_ERROR && actionsEnabled
                        val canSkip = actionsEnabled && index >= processed &&
                            segmentState != M3u8Downloader.SEGMENT_DONE &&
                            segmentState != M3u8Downloader.SEGMENT_SKIPPED
                        val isSkipped = segmentState == M3u8Downloader.SEGMENT_SKIPPED
                        val resumeLabel = if (state.resumable && index == processed) {
                            "继续下载"
                        } else {
                            "从此续传"
                        }
                        SegmentCell(
                            number = index + 1,
                            state = segmentState,
                            onClick = if (canRetry) onRetryFailed else null,
                            onDownload = if (actionsEnabled) ({ onDownloadSegment(index) }) else null,
                            onRetry = if (canRetry) ({ onRetryFailed() }) else null,
                            onSkip = if (canSkip) ({ onSkipSegment(index) }) else null,
                            onResumeFrom = if (actionsEnabled && !isSkipped) {
                                ({ onResumeFromSegment(index) })
                            } else null,
                            onRestore = if (actionsEnabled && isSkipped) {
                                ({ onResumeFromSegment(index) })
                            } else null,
                            resumeLabel = resumeLabel,
                            onDetails = { onShowDetails(index) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewInfo(preview: PreviewUi) {
    val parts = buildList {
        preview.variantLabel?.takeIf { it.isNotBlank() }?.let { add("清晰度 $it") }
        add("${preview.segmentCount} 个分片")
        val duration = formatDuration(preview.durationSeconds)
        if (duration.isNotEmpty()) add("时长 $duration")
        add(if (preview.encrypted) "AES-128" else "未加密")
        add(if (preview.fmp4) "MP4" else "TS")
        add("文件名 ${preview.fileName}")
    }
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SegmentCell(
    number: Int,
    state: Int,
    onClick: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onSkip: (() -> Unit)?,
    onResumeFrom: (() -> Unit)?,
    onRestore: (() -> Unit)?,
    resumeLabel: String,
    onDetails: (() -> Unit)?
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val background = when (state) {
        M3u8Downloader.SEGMENT_DOWNLOADING -> MaterialTheme.colorScheme.primary
        M3u8Downloader.SEGMENT_DONE -> Color(0xFF2E7D32)
        M3u8Downloader.SEGMENT_ERROR -> MaterialTheme.colorScheme.error
        M3u8Downloader.SEGMENT_SKIPPED -> Color(0xFFFFE0B2)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val foreground = when (state) {
        M3u8Downloader.SEGMENT_DOWNLOADING -> MaterialTheme.colorScheme.onPrimary
        M3u8Downloader.SEGMENT_DONE -> Color.White
        M3u8Downloader.SEGMENT_ERROR -> MaterialTheme.colorScheme.onError
        M3u8Downloader.SEGMENT_SKIPPED -> Color(0xFF5D4037)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val hasMenu = onDownload != null || onRetry != null || onSkip != null ||
        onResumeFrom != null || onRestore != null || onDetails != null
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(MaterialTheme.shapes.small)
            .background(background)
            .combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = if (hasMenu) ({ menuOpen = true }) else null
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = number.toString(),
            color = foreground,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1
        )
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false }
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = "第 $number 个分片",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                enabled = false,
                onClick = {}
            )
            DropdownMenuItem(
                text = { Text("下载此分片") },
                enabled = onDownload != null,
                onClick = {
                    menuOpen = false
                    onDownload?.invoke()
                }
            )
            if (onRetry != null) {
                DropdownMenuItem(
                    text = { Text("重试此分片") },
                    onClick = {
                        menuOpen = false
                        onRetry.invoke()
                    }
                )
            }
            if (onRestore != null) {
                DropdownMenuItem(
                    text = { Text("恢复此分片") },
                    onClick = {
                        menuOpen = false
                        onRestore.invoke()
                    }
                )
            } else {
                DropdownMenuItem(
                    text = { Text(resumeLabel) },
                    enabled = onResumeFrom != null,
                    onClick = {
                        menuOpen = false
                        onResumeFrom?.invoke()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("跳过此分片") },
                enabled = onSkip != null,
                onClick = {
                    menuOpen = false
                    onSkip?.invoke()
                }
            )
            DropdownMenuItem(
                text = { Text("分片详情") },
                enabled = onDetails != null,
                onClick = {
                    menuOpen = false
                    onDetails?.invoke()
                }
            )
        }
    }
}

@Composable
private fun SegmentDetailDialog(
    index: Int,
    segmentState: Int,
    detail: SegmentDetailUi?,
    onDismiss: () -> Unit
) {
    val statusLabel = when (segmentState) {
        M3u8Downloader.SEGMENT_DOWNLOADING -> "下载中"
        M3u8Downloader.SEGMENT_DONE -> "已完成"
        M3u8Downloader.SEGMENT_ERROR -> "下载失败"
        M3u8Downloader.SEGMENT_SKIPPED -> "已跳过"
        else -> "待下载"
    }
    val lines = buildList {
        add("状态：$statusLabel")
        if (detail == null) {
            add("详细信息不可用（尚未解析播放列表）")
        } else {
            val duration = formatDuration(detail.durationSeconds)
            add("时长：${duration.ifEmpty { "未知" }}")
            add("加密：${detail.method.ifEmpty { "NONE" }}")
            detail.keyUri?.let { add("密钥：$it") }
            detail.iv?.let { add("IV：$it") }
            if (detail.rangeLength > 0) {
                add("字节范围：${detail.rangeStart} + ${detail.rangeLength}")
            } else {
                add("字节范围：完整分片")
            }
            detail.mapUrl?.let { add("初始化分片：$it") }
            add("地址：${detail.url}")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("第 ${index + 1} 个分片") },
        text = {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

private fun formatDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    if (total <= 0) return ""
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, secs)
    }
}
