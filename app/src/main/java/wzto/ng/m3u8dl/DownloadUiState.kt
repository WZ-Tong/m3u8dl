package wzto.ng.m3u8dl

internal data class SegmentDetailUi(
    val url: String,
    val durationSeconds: Double,
    val method: String,
    val keyUri: String?,
    val iv: String?,
    val rangeStart: Long,
    val rangeLength: Long,
    val mapUrl: String?
)

internal data class PreviewUi(
    val segmentCount: Int,
    val durationSeconds: Double,
    val encrypted: Boolean,
    val fmp4: Boolean,
    val fileName: String,
    val variantLabel: String?,
    val sourceUrl: String = "",
    val segments: List<SegmentDetailUi> = emptyList()
)

internal data class UiState(
    val running: Boolean = false,
    val parsing: Boolean = false,
    val segmentDownloadingIndex: Int = -1,
    val resumable: Boolean = false,
    val resumeSummary: String? = null,
    val status: String = "",
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val isError: Boolean = false,
    val isSuccess: Boolean = false,
    val preview: PreviewUi? = null,
    val segmentStates: List<Int> = emptyList()
)
