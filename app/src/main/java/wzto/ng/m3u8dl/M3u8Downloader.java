package wzto.ng.m3u8dl;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class M3u8Downloader {

    public static final int SEGMENT_PENDING = 0;
    public static final int SEGMENT_DOWNLOADING = 1;
    public static final int SEGMENT_DONE = 2;
    public static final int SEGMENT_ERROR = 3;
    public static final int SEGMENT_SKIPPED = 4;

    public interface Listener {
        void onStatus(String message);

        void onProgress(int done, int total);

        default void onSegmentsReady(int total) {
        }

        default void onSegmentState(int index, int state) {
        }

        default void onPreview(Preview preview) {
        }
    }

    public static final class Result {
        public final String savedName;
        public final int segmentCount;
        public final int threads;
        public final String container;
        public final boolean encrypted;

        Result(String savedName, int segmentCount, int threads, String container, boolean encrypted) {
            this.savedName = savedName;
            this.segmentCount = segmentCount;
            this.threads = threads;
            this.container = container;
            this.encrypted = encrypted;
        }
    }

    public static final class SegmentInfo {
        public final String url;
        public final double durationSeconds;
        public final String method;
        public final String keyUri;
        public final String iv;
        public final long rangeStart;
        public final long rangeLength;
        public final String mapUrl;

        SegmentInfo(String url, double durationSeconds, String method, String keyUri, String iv,
                long rangeStart, long rangeLength, String mapUrl) {
            this.url = url;
            this.durationSeconds = durationSeconds;
            this.method = method;
            this.keyUri = keyUri;
            this.iv = iv;
            this.rangeStart = rangeStart;
            this.rangeLength = rangeLength;
            this.mapUrl = mapUrl;
        }
    }

    public static final class PendingInfo {
        public final String url;
        public final int totalSegments;
        public final int writtenSegments;
        public final int[] skipped;

        PendingInfo(String url, int totalSegments, int writtenSegments, int[] skipped) {
            this.url = url;
            this.totalSegments = totalSegments;
            this.writtenSegments = writtenSegments;
            this.skipped = skipped;
        }
    }

    public static final class Preview {        public final int segmentCount;
        public final double durationSeconds;
        public final boolean encrypted;
        public final boolean fmp4;
        public final String fileName;
        public final String variantLabel;
        public final List<SegmentInfo> segments;

        Preview(int segmentCount, double durationSeconds, boolean encrypted, boolean fmp4,
                String fileName, String variantLabel, List<SegmentInfo> segments) {
            this.segmentCount = segmentCount;
            this.durationSeconds = durationSeconds;
            this.encrypted = encrypted;
            this.fmp4 = fmp4;
            this.fileName = fileName;
            this.variantLabel = variantLabel;
            this.segments = segments;
        }
    }

    public static final class Options {
        /** 0 表示自动选择。 */
        public int threads = 0;
        /** 自定义输出文件名（不含扩展名亦可），留空时自动识别。 */
        public String fileName = "";
        /** 手动 AES-128 密钥：密钥链接（http/https、相对 m3u8 的路径、data: URI）或 16 字节 Hex/Base64。 */
        public String manualKey = "";
        /** 手动 IV（16 字节 Hex 或 Base64），非空时覆盖播放列表 IV。 */
        public String manualIv = "";
        /** 相邻 HTTP 请求的最小全局间隔（毫秒），0 表示不限速。 */
        public long requestIntervalMs = 0;
        /** 新任务开始前预先跳过的分片序号（0 基）。 */
        public int[] initialSkipped = new int[0];
        /** true 时忽略已有断点，强制从零开始新任务。 */
        public boolean forceRestart = false;
        public AtomicBoolean cancelled = new AtomicBoolean(false);
    }

    private static final int BUFFER_WINDOW_LIMIT = 24;
    private static final int SEGMENT_ATTEMPTS = 3;
    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";

    private final Map<String, String> headers;
    private final String manualKeyInput;
    private final byte[] manualIv;
    private final String playlistUrl;
    private final HlsHttp.CookieJar cookieJar;
    private byte[] manualKey;
    private final Map<String, byte[]> keyCache = new HashMap<>();
    private final Object keyLock = new Object();
    private final Object rateLock = new Object();
    private long nextRequestAtNanos = 0L;

    private M3u8Downloader(Map<String, String> headers, String manualKeyInput,
            byte[] manualIv, String playlistUrl, HlsHttp.CookieJar cookieJar) {
        this.headers = headers;
        this.manualKeyInput = manualKeyInput;
        this.manualIv = manualIv;
        this.playlistUrl = playlistUrl;
        this.cookieJar = cookieJar;
    }

    public static Map<String, String> parseHeaders(String raw) {
        return HlsHttp.parseHeaders(raw);
    }

    public static byte[] parseKeyMaterial(String input, String label) {
        return HlsCrypto.parseKeyMaterial(input, label);
    }

    static int resolveThreads(int requested, int segmentCount) {
        int threads;
        if (requested > 0) {
            threads = requested;
        } else {
            int cores = Runtime.getRuntime().availableProcessors();
            threads = Math.max(3, Math.min(6, cores));
        }
        threads = Math.max(1, Math.min(32, threads));
        if (segmentCount > 0) threads = Math.min(threads, segmentCount);
        return Math.max(1, threads);
    }

    public static Preview preview(String url, Map<String, String> headers,
            Options options, Listener listener) throws Exception {
        Map<String, String> requestHeaders = new LinkedHashMap<>(headers);
        HlsHttp.putDefaultHeader(requestHeaders, "User-Agent", DEFAULT_USER_AGENT);
        HlsHttp.putDefaultHeader(requestHeaders, "Accept", "*/*");

        HlsHttp.CookieJar cookieJar = new HlsHttp.CookieJar();
        ResolvedPlaylist resolved = resolvePlaylist(url, requestHeaders, options, listener, cookieJar);
        HlsParser.Playlist media = resolved.media;
        if (media.segments.isEmpty()) {
            throw new IOException("播放列表中没有找到分片，请确认链接有效");
        }
        boolean encrypted = validateMethods(media.segments);
        double duration = 0;
        for (HlsParser.Segment segment : media.segments) duration += segment.duration;
        String fileName = FileNameResolver.deriveFileName(url, resolved.contentDisposition, options.fileName)
                + (media.fmp4 ? ".mp4" : ".ts");
        return new Preview(media.segments.size(), duration, encrypted, media.fmp4,
                fileName, resolved.variantLabel, buildSegmentInfos(media.segments));
    }

    public static Result download(Context context, String url, Map<String, String> headers,
            Options options, Listener listener) throws Exception {
        Map<String, String> requestHeaders = new LinkedHashMap<>(headers);
        HlsHttp.putDefaultHeader(requestHeaders, "User-Agent", DEFAULT_USER_AGENT);
        HlsHttp.putDefaultHeader(requestHeaders, "Accept", "*/*");

        byte[] manualIvBytes = null;
        if (options.manualIv != null && !options.manualIv.trim().isEmpty()) {
            manualIvBytes = HlsCrypto.parseKeyMaterial(options.manualIv, "手动 IV");
        }
        String manualKeyInput = options.manualKey == null ? null : options.manualKey.trim();
        if (manualKeyInput != null && manualKeyInput.isEmpty()) manualKeyInput = null;

        HlsHttp.CookieJar cookieJar = new HlsHttp.CookieJar();
        ResolvedPlaylist resolved = resolvePlaylist(url, requestHeaders, options, listener, cookieJar);
        HlsParser.Playlist media = resolved.media;
        List<HlsParser.Segment> segments = media.segments;
        if (segments.isEmpty()) {
            throw new IOException("播放列表中没有找到分片，请确认链接有效");
        }
        boolean encrypted = validateMethods(segments);

        M3u8Downloader downloader = new M3u8Downloader(
                requestHeaders, manualKeyInput, manualIvBytes, resolved.playlistUrl, cookieJar);
        if (encrypted && manualKeyInput != null) {
            downloader.prepareManualKey();
        }

        int total = segments.size();
        int threads = resolveThreads(options.threads, total);
        String container = media.fmp4 ? "MP4" : "TS";
        String mimeType = media.fmp4 ? "video/mp4" : "video/mp2t";
        String fileName = FileNameResolver.deriveFileName(url, resolved.contentDisposition, options.fileName)
                + (media.fmp4 ? ".mp4" : ".ts");

        File partFile = DownloadJobStore.partFile(context);
        DownloadJobStore.State saved = DownloadJobStore.load(context);
        boolean canResume = !options.forceRestart
                && saved != null
                && saved.url.equals(url)
                && saved.totalSegments == total
                && saved.outputName.equals(fileName)
                && saved.writtenSegments >= 0
                && saved.writtenSegments <= total
                && saved.writtenBytes >= 0
                && partFile.isFile()
                && partFile.length() >= saved.writtenBytes;
        int written;
        long writtenBytes;
        String lastMapKey;
        Set<Integer> skipped = new HashSet<>();
        List<Long> offsets;
        if (canResume) {
            written = saved.writtenSegments;
            writtenBytes = saved.writtenBytes;
            for (Integer index : saved.skipped) {
                if (index != null && index >= 0 && index < total) skipped.add(index);
            }
            offsets = (saved.offsets != null && saved.offsets.size() == written + 1)
                    ? new ArrayList<>(saved.offsets) : null;
            DownloadJobStore.truncate(partFile, writtenBytes);
            lastMapKey = lastMapKeyForPrefix(segments, written, skipped);
        } else {
            DownloadJobStore.clear(context);
            written = 0;
            writtenBytes = 0;
            offsets = new ArrayList<>();
            offsets.add(0L);
            lastMapKey = null;
            if (options.initialSkipped != null) {
                for (int value : options.initialSkipped) {
                    if (value >= 0 && value < total) skipped.add(value);
                }
            }
        }

        DownloadJobStore.State job = new DownloadJobStore.State();
        job.url = url;
        job.outputName = fileName;
        job.totalSegments = total;
        syncJob(job, written, writtenBytes, lastMapKey, offsets, skipped);
        DownloadJobStore.save(context, job);

        double duration = 0;
        for (HlsParser.Segment segment : segments) duration += segment.duration;
        listener.onPreview(new Preview(total, duration, encrypted, media.fmp4, fileName,
                resolved.variantLabel, buildSegmentInfos(segments)));
        listener.onSegmentsReady(total);
        for (Integer index : skipped) listener.onSegmentState(index, SEGMENT_SKIPPED);
        listener.onProgress(written, total);
        if (written > 0) {
            listener.onStatus("继续上次下载：已完成 " + written + " / " + total + " 个分片");
        } else {
            StringBuilder info = new StringBuilder();
            info.append("共 ").append(total).append(" 个分片 · ").append(threads).append(" 线程")
                    .append(" · ").append(container);
            if (encrypted) info.append(" · AES-128");
            info.append("，开始下载…");
            listener.onStatus(info.toString());
        }

        FileOutputStream partialOut = new FileOutputStream(partFile, canResume);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        boolean completed = false;
        try {
            Map<Integer, Future<byte[]>> inFlight = new HashMap<>();
            int submitted = written;
            int window = Math.min(threads * 2, BUFFER_WINDOW_LIMIT);
            while (written < total) {
                checkCancelled(options);
                if (skipped.contains(written)) {
                    listener.onSegmentState(written, SEGMENT_SKIPPED);
                    written++;
                    if (offsets != null) offsets.add(writtenBytes);
                    syncJob(job, written, writtenBytes, lastMapKey, offsets, skipped);
                    DownloadJobStore.save(context, job);
                    listener.onProgress(written, total);
                    continue;
                }
                while (submitted < total && submitted - written < window) {
                    if (skipped.contains(submitted)) {
                        listener.onSegmentState(submitted, SEGMENT_SKIPPED);
                        submitted++;
                        continue;
                    }
                    final int index = submitted;
                    final HlsParser.Segment segment = segments.get(index);
                    inFlight.put(index, pool.submit(() -> {
                        listener.onSegmentState(index, SEGMENT_DOWNLOADING);
                        byte[] data = downloader.downloadSegment(segment, options);
                        listener.onSegmentState(index, SEGMENT_DONE);
                        return data;
                    }));
                    submitted++;
                }
                HlsParser.Segment current = segments.get(written);
                if (current.mapUrl != null) {
                    String mapKey = current.mapUrl + "#" + current.mapRangeStart
                            + "#" + current.mapRangeLength;
                    if (!mapKey.equals(lastMapKey)) {
                        listener.onStatus("正在下载初始化分片…");
                        byte[] mapData = downloader.downloadMap(current, options);
                        partialOut.write(mapData);
                        writtenBytes += mapData.length;
                        lastMapKey = mapKey;
                        syncJob(job, written, writtenBytes, lastMapKey, offsets, skipped);
                        DownloadJobStore.save(context, job);
                    }
                }
                Future<byte[]> future = inFlight.remove(written);
                byte[] data;
                try {
                    data = awaitSegment(future, options);
                } catch (Exception e) {
                    listener.onSegmentState(written, SEGMENT_ERROR);
                    throw e;
                }
                partialOut.write(data);
                written++;
                writtenBytes += data.length;
                if (offsets != null) offsets.add(writtenBytes);
                syncJob(job, written, writtenBytes, lastMapKey, offsets, skipped);
                DownloadJobStore.save(context, job);
                listener.onProgress(written, total);
            }
            partialOut.close();
            partialOut = null;
            pool.shutdownNow();

            listener.onStatus("正在保存到 Download 目录…");
            DownloadSink sink = DownloadSink.create(context.getContentResolver(), fileName, mimeType);
            try {
                sink.copyFrom(partFile);
                sink.finish();
            } catch (Exception e) {
                sink.abort();
                throw e;
            }
            String savedName = DownloadSink.queryDisplayName(
                    context.getContentResolver(), sink.uri(), fileName);
            DownloadJobStore.clear(context);
            completed = true;
            return new Result(savedName, total, threads, container, encrypted);
        } finally {
            pool.shutdownNow();
            if (partialOut != null) {
                try {
                    partialOut.close();
                } catch (Exception ignored) {
                }
            }
            // 暂停/失败都保留已写入的分片与任务元数据，供后续断点续传。
        }
    }

    public static String pendingSummary(Context context) {
        return DownloadJobStore.pendingSummary(context);
    }

    public static PendingInfo pendingInfo(Context context) {
        DownloadJobStore.State state = DownloadJobStore.load(context);
        if (state == null || state.totalSegments <= 0) return null;
        if (!DownloadJobStore.partFile(context).isFile()) return null;
        int[] skipped = new int[state.skipped.size()];
        int cursor = 0;
        for (Integer index : state.skipped) skipped[cursor++] = index;
        return new PendingInfo(state.url, state.totalSegments, state.writtenSegments, skipped);
    }

    public static String friendlyError(Throwable error) {
        return ErrorMessages.describe(error);
    }

    public static String downloadSingleSegment(Context context, String url, Map<String, String> headers,
            Options options, int index, Listener listener) throws Exception {
        Map<String, String> requestHeaders = new LinkedHashMap<>(headers);
        HlsHttp.putDefaultHeader(requestHeaders, "User-Agent", DEFAULT_USER_AGENT);
        HlsHttp.putDefaultHeader(requestHeaders, "Accept", "*/*");

        byte[] manualIvBytes = null;
        if (options.manualIv != null && !options.manualIv.trim().isEmpty()) {
            manualIvBytes = HlsCrypto.parseKeyMaterial(options.manualIv, "手动 IV");
        }
        String manualKeyInput = options.manualKey == null ? null : options.manualKey.trim();
        if (manualKeyInput != null && manualKeyInput.isEmpty()) manualKeyInput = null;

        HlsHttp.CookieJar cookieJar = new HlsHttp.CookieJar();
        ResolvedPlaylist resolved = resolvePlaylist(url, requestHeaders, options, listener, cookieJar);
        HlsParser.Playlist media = resolved.media;
        List<HlsParser.Segment> segments = media.segments;
        if (segments.isEmpty()) {
            throw new IOException("播放列表中没有找到分片，请确认链接有效");
        }
        if (index < 0 || index >= segments.size()) {
            throw new IOException("分片序号超出范围");
        }
        boolean encrypted = validateMethods(segments);
        M3u8Downloader downloader = new M3u8Downloader(
                requestHeaders, manualKeyInput, manualIvBytes, resolved.playlistUrl, cookieJar);
        if (encrypted && manualKeyInput != null) {
            downloader.prepareManualKey();
        }

        listener.onStatus("正在下载第 " + (index + 1) + " 个分片…");
        HlsParser.Segment segment = segments.get(index);
        byte[] mapData = null;
        if (segment.mapUrl != null) {
            mapData = downloader.downloadMap(segment, options);
        }
        byte[] data = downloader.downloadSegment(segment, options);

        String extension = media.fmp4 ? ".mp4" : ".ts";
        String mimeType = media.fmp4 ? "video/mp4" : "video/mp2t";
        String fileName = FileNameResolver.deriveFileName(url, resolved.contentDisposition, options.fileName)
                + "_" + (index + 1) + extension;
        DownloadSink sink = DownloadSink.create(context.getContentResolver(), fileName, mimeType);
        try {
            if (mapData != null) sink.write(mapData, 0, mapData.length);
            sink.write(data, 0, data.length);
            sink.finish();
        } catch (Exception e) {
            sink.abort();
            throw e;
        }
        return DownloadSink.queryDisplayName(context.getContentResolver(), sink.uri(), fileName);
    }

    public static void clearPending(Context context) {
        DownloadJobStore.clear(context);
    }

    public static void skipPendingSegment(Context context, int index) throws IOException {
        DownloadJobStore.State job = requirePendingJob(context, index);
        if (index < job.writtenSegments) {
            throw new IOException("第 " + (index + 1) + " 个分片已完成，无法跳过");
        }
        job.skipped.add(index);
        DownloadJobStore.save(context, job);
    }

    public static void setResumePoint(Context context, int index) throws IOException {
        DownloadJobStore.State job = requirePendingJob(context, index);
        Set<Integer> skipped = new HashSet<>(job.skipped);
        skipped.removeIf(value -> value >= index);
        if (index < job.writtenSegments) {
            if (job.offsets == null || job.offsets.size() != job.writtenSegments + 1) {
                // 旧版本任务没有分片偏移记录：放弃已有部分，从目标分片重新开始。
                File part = DownloadJobStore.partFile(context);
                if (part.isFile()) {
                    DownloadJobStore.truncate(part, 0);
                } else if (!part.createNewFile()) {
                    throw new IOException("无法重建未完成的分片文件");
                }
                Set<Integer> freshSkipped = new HashSet<>();
                for (int i = 0; i < index; i++) freshSkipped.add(i);
                job.offsets = new ArrayList<>();
                job.offsets.add(0L);
                job.writtenSegments = 0;
                job.writtenBytes = 0;
                job.skipped = freshSkipped;
                DownloadJobStore.save(context, job);
                return;
            }
            long newBytes = job.offsets.get(index);
            File part = DownloadJobStore.partFile(context);
            if (!part.isFile() || part.length() < newBytes) {
                throw new IOException("未完成的分片数据不完整，无法从此分片继续");
            }
            DownloadJobStore.truncate(part, newBytes);
            job.offsets = new ArrayList<>(job.offsets.subList(0, index + 1));
            job.writtenSegments = index;
            job.writtenBytes = newBytes;
            job.skipped = skipped;
        } else if (index > job.writtenSegments) {
            for (int i = job.writtenSegments; i < index; i++) skipped.add(i);
            job.skipped = skipped;
        } else {
            job.skipped = skipped;
        }
        DownloadJobStore.save(context, job);
    }

    private static DownloadJobStore.State requirePendingJob(Context context, int index)
            throws IOException {
        DownloadJobStore.State job = DownloadJobStore.load(context);
        if (job == null || job.totalSegments <= 0) {
            throw new IOException("暂无可操作的分片任务，请先开始下载");
        }
        if (index < 0 || index >= job.totalSegments) {
            throw new IOException("分片序号超出范围");
        }
        return job;
    }

    private static String lastMapKeyForPrefix(List<HlsParser.Segment> segments, int written,
            Set<Integer> skipped) {
        String last = null;
        for (int i = 0; i < written && i < segments.size(); i++) {
            if (skipped.contains(i)) continue;
            HlsParser.Segment segment = segments.get(i);
            if (segment.mapUrl != null) {
                last = segment.mapUrl + "#" + segment.mapRangeStart + "#" + segment.mapRangeLength;
            }
        }
        return last;
    }

    private static List<SegmentInfo> buildSegmentInfos(List<HlsParser.Segment> segments) {
        List<SegmentInfo> infos = new ArrayList<>(segments.size());
        for (HlsParser.Segment segment : segments) {
            infos.add(new SegmentInfo(
                    segment.url,
                    segment.duration,
                    segment.method,
                    segment.keyUri,
                    bytesToHex(segment.iv),
                    segment.rangeStart,
                    segment.rangeLength,
                    segment.mapUrl));
        }
        return infos;
    }

    private static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x", value & 0xff));
        }
        return "0x" + builder;
    }

    private static void syncJob(DownloadJobStore.State job, int written, long writtenBytes,
            String lastMapKey, List<Long> offsets, Set<Integer> skipped) {
        job.writtenSegments = written;
        job.writtenBytes = writtenBytes;
        job.mapKey = lastMapKey == null ? "" : lastMapKey;
        job.offsets = offsets;
        job.skipped = new HashSet<>(skipped);
    }

    private static boolean validateMethods(List<HlsParser.Segment> segments) throws IOException {
        boolean encrypted = false;
        for (HlsParser.Segment segment : segments) {
            if (segment.method != null && !"NONE".equals(segment.method)
                    && !"AES-128".equals(segment.method)) {
                throw new IOException("不支持的加密方式: " + segment.method + "（当前支持 AES-128 与无加密）");
            }
            if ("AES-128".equals(segment.method)) encrypted = true;
        }
        return encrypted;
    }

    private static ResolvedPlaylist resolvePlaylist(String url, Map<String, String> requestHeaders,
            Options options, Listener listener, HlsHttp.CookieJar cookieJar) throws Exception {
        String playlistUrl = url;
        HlsHttp.Response playlistResponse = null;
        String playlistText = null;
        String selectedVariant = null;
        for (int depth = 0; depth < 4; depth++) {
            checkCancelled(options);
            listener.onStatus(depth == 0 ? "正在获取播放列表…"
                    : (selectedVariant != null
                            ? "已选择清晰度：" + selectedVariant + "，正在获取子播放列表…"
                            : "正在获取子播放列表…"));
            playlistResponse = HlsHttp.fetch(playlistUrl, requestHeaders, 0, 0, cookieJar);
            playlistText = HlsHttp.decodeText(playlistResponse.body);
            validatePlaylistText(playlistText, playlistUrl);
            if (!playlistText.contains("#EXT-X-STREAM-INF")) break;
            HlsParser.Variant variant = HlsParser.selectBestVariant(playlistText, playlistUrl);
            if (variant == null) throw new IOException("主播放列表中没有可用的清晰度");
            selectedVariant = variant.label();
            playlistUrl = variant.url;
            playlistResponse = null;
            playlistText = null;
        }
        if (playlistText == null) {
            listener.onStatus(selectedVariant != null
                    ? "已选择清晰度：" + selectedVariant + "，正在获取子播放列表…"
                    : "正在获取子播放列表…");
            playlistResponse = HlsHttp.fetch(playlistUrl, requestHeaders, 0, 0, cookieJar);
            playlistText = HlsHttp.decodeText(playlistResponse.body);
            validatePlaylistText(playlistText, playlistUrl);
        }
        HlsParser.Playlist media = HlsParser.parse(playlistText, playlistUrl);
        return new ResolvedPlaylist(playlistUrl, playlistResponse.contentDisposition, media, selectedVariant);
    }

    private static void validatePlaylistText(String text, String url) throws IOException {
        String trimmed = text.trim();
        if (trimmed.startsWith("#EXTM3U")) return;
        String lower = trimmed.length() > 512
                ? trimmed.substring(0, 512).toLowerCase(Locale.US) : trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("<?xml") || lower.contains("<mpd")) {
            throw new IOException("链接返回的是 DASH(MPD) 播放列表，当前仅支持 m3u8");
        }
        if (lower.startsWith("<!doctype") || lower.contains("<html") || lower.startsWith("<")) {
            throw new IOException("链接返回的是网页或 XML 而不是 m3u8，请填写直接的 m3u8 地址并检查请求头");
        }
        throw new IOException("链接返回的不是有效的 m3u8 播放列表（需以 #EXTM3U 开头）");
    }

    private static byte[] awaitSegment(Future<byte[]> future, Options options) throws Exception {
        while (true) {
            checkCancelled(options);
            try {
                return future.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // 继续等待，同时响应取消。
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("下载被中断", e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException("分片下载失败", cause);
            }
        }
    }

    private byte[] downloadSegment(HlsParser.Segment segment, Options options) throws Exception {
        checkCancelled(options);
        byte[] data = fetchPart(segment.url, segment.rangeStart, segment.rangeLength, options);
        return decryptIfNeeded(data, segment, options);
    }

    private byte[] downloadMap(HlsParser.Segment segment, Options options) throws Exception {
        checkCancelled(options);
        byte[] data = fetchPart(segment.mapUrl, segment.mapRangeStart, segment.mapRangeLength, options);
        return decryptIfNeeded(data, segment, options);
    }

    private void throttle(Options options) throws IOException {
        long intervalMs = options == null ? 0 : options.requestIntervalMs;
        if (intervalMs <= 0) return;
        long intervalNanos = intervalMs * 1_000_000L;
        long waitNanos;
        synchronized (rateLock) {
            long now = System.nanoTime();
            if (nextRequestAtNanos <= now) {
                nextRequestAtNanos = now + intervalNanos;
                return;
            }
            waitNanos = nextRequestAtNanos - now;
            nextRequestAtNanos += intervalNanos;
        }
        long deadline = System.nanoTime() + waitNanos;
        while (true) {
            checkCancelled(options);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                Thread.sleep(Math.min(100L, remaining / 1_000_000L + 1L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("下载被中断", e);
            }
        }
    }

    private void prepareManualKey() throws Exception {
        if (manualKey != null || manualKeyInput == null) return;
        String value = manualKeyInput.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).trim();
        }
        byte[] key = null;
        if (value.startsWith("data:")) {
            key = HlsCrypto.decodeDataUri(value);
        } else {
            try {
                key = HlsCrypto.parseKeyMaterial(value, "手动密钥");
            } catch (IllegalArgumentException notKeyMaterial) {
                key = null;
            }
            if (key == null) {
                String keyUrl = (value.startsWith("http://") || value.startsWith("https://"))
                        ? value : HlsHttp.resolveUrl(playlistUrl, value);
                try {
                    key = HlsHttp.fetch(keyUrl, headers, 0, 0, cookieJar).body;
                } catch (Exception e) {
                    throw new IOException("获取手动密钥失败: " + ErrorMessages.describe(e), e);
                }
            }
        }
        if (key == null || key.length != 16) {
            throw new IOException("手动密钥长度不正确: " + (key == null ? 0 : key.length));
        }
        manualKey = key;
    }

    private byte[] decryptIfNeeded(byte[] data, HlsParser.Segment segment, Options options)
            throws Exception {
        if (!"AES-128".equals(segment.method)) return data;
        byte[] key = manualKey != null ? manualKey : getKey(segment.keyUri, options);
        byte[] iv = manualIv != null ? manualIv
                : (segment.iv != null ? segment.iv : HlsCrypto.sequenceIv(segment.sequence));
        return HlsCrypto.decryptAes128(data, key, iv);
    }

    private byte[] fetchPart(String partUrl, long rangeStart, long rangeLength, Options options)
            throws Exception {
        Exception lastError = null;
        for (int attempt = 1; attempt <= SEGMENT_ATTEMPTS; attempt++) {
            checkCancelled(options);
            try {
                throttle(options);
                return HlsHttp.fetch(partUrl, headers, rangeStart, rangeLength, cookieJar).body;
            } catch (Exception e) {
                if (options != null && options.cancelled != null && options.cancelled.get()) {
                    throw e;
                }
                lastError = e;
                if (attempt < SEGMENT_ATTEMPTS) {
                    try {
                        Thread.sleep(300L * attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    }
                }
            }
        }
        String detail = lastError != null ? ErrorMessages.describe(lastError) : "未知错误";
        throw new IOException("分片下载失败: " + partUrl + " (" + detail + ")", lastError);
    }

    private static void checkCancelled(Options options) throws IOException {
        if (options != null && options.cancelled != null && options.cancelled.get()) {
            throw new IOException("已取消下载");
        }
    }

    private byte[] getKey(String keyUri, Options options) throws Exception {
        if (keyUri == null) {
            throw new IOException("加密播放列表缺少 KEY URI，可在“手动密钥”中填写密钥");
        }
        if (keyUri.startsWith("data:")) return HlsCrypto.decodeDataUri(keyUri);
        synchronized (keyLock) {
            byte[] cached = keyCache.get(keyUri);
            if (cached != null) return cached;
        }
        byte[] key;
        try {
            throttle(options);
            key = HlsHttp.fetch(keyUri, headers, 0, 0, cookieJar).body;
        } catch (Exception e) {
            throw new IOException("获取解密密钥失败: " + ErrorMessages.describe(e), e);
        }
        if (key.length != 16) {
            throw new IOException("AES-128 密钥长度不正确: " + key.length);
        }
        synchronized (keyLock) {
            keyCache.put(keyUri, key);
        }
        return key;
    }

    private static final class ResolvedPlaylist {
        final String playlistUrl;
        final String contentDisposition;
        final HlsParser.Playlist media;
        final String variantLabel;

        ResolvedPlaylist(String playlistUrl, String contentDisposition,
                HlsParser.Playlist media, String variantLabel) {
            this.playlistUrl = playlistUrl;
            this.contentDisposition = contentDisposition;
            this.media = media;
            this.variantLabel = variantLabel;
        }
    }
}
