package wzto.ng.m3u8dl;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class HlsParser {

    private HlsParser() {
    }

    static final class Playlist {
        final List<Segment> segments;
        final boolean fmp4;

        Playlist(List<Segment> segments, boolean fmp4) {
            this.segments = segments;
            this.fmp4 = fmp4;
        }
    }

    static final class Segment {
        final String url;
        final String method;
        final String keyUri;
        final byte[] iv;
        final long sequence;
        final long rangeStart;
        final long rangeLength;
        final String mapUrl;
        final long mapRangeStart;
        final long mapRangeLength;
        final double duration;

        Segment(String url, String method, String keyUri, byte[] iv, long sequence,
                long rangeStart, long rangeLength, String mapUrl,
                long mapRangeStart, long mapRangeLength, double duration) {
            this.url = url;
            this.method = method;
            this.keyUri = keyUri;
            this.iv = iv;
            this.sequence = sequence;
            this.rangeStart = rangeStart;
            this.rangeLength = rangeLength;
            this.mapUrl = mapUrl;
            this.mapRangeStart = mapRangeStart;
            this.mapRangeLength = mapRangeLength;
            this.duration = duration;
        }
    }

    static final class Variant {
        final String url;
        final long bandwidth;
        final String resolution;

        Variant(String url, long bandwidth, String resolution) {
            this.url = url;
            this.bandwidth = bandwidth;
            this.resolution = resolution;
        }

        String label() {
            StringBuilder builder = new StringBuilder();
            if (resolution != null && !resolution.isEmpty()) builder.append(resolution);
            if (bandwidth > 0) {
                if (builder.length() > 0) builder.append(" · ");
                builder.append(bandwidth / 1000).append(" kbps");
            }
            return builder.length() > 0 ? builder.toString() : "默认清晰度";
        }
    }

    static Playlist parse(String text, String baseUrl) throws IOException {
        List<Segment> segments = new ArrayList<>();
        String method = "NONE";
        String keyUri = null;
        byte[] iv = null;
        boolean keyIsIdentity = false;
        Map<String, String> variables = parseVariables(text, baseUrl);
        long mediaSequence = 0;
        String mapUrl = null;
        long mapRangeStart = 0;
        long mapRangeLength = 0;
        boolean fmp4 = false;
        String pendingRange = null;
        double pendingDuration = 0;
        Map<String, Long> nextRangeOffsets = new HashMap<>();

        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF:")) {
                    String value = line.substring("#EXTINF:".length());
                    int comma = value.indexOf(',');
                    if (comma >= 0) value = value.substring(0, comma);
                    try {
                        pendingDuration = Double.parseDouble(value.trim());
                    } catch (NumberFormatException ignored) {
                        pendingDuration = 0;
                    }
                } else if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    try {
                        mediaSequence = Long.parseLong(
                                line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
                    } catch (NumberFormatException ignored) {
                    }
                } else if (line.startsWith("#EXT-X-KEY:")) {
                    Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-KEY:".length()));
                    String keyMethod = attrs.get("METHOD");
                    String keyFormat = attrs.get("KEYFORMAT");
                    boolean identityKey = keyFormat == null || keyFormat.isEmpty()
                            || "identity".equalsIgnoreCase(keyFormat);
                    if (keyMethod == null || "NONE".equalsIgnoreCase(keyMethod)) {
                        method = "NONE";
                        keyUri = null;
                        iv = null;
                        keyIsIdentity = false;
                    } else if (identityKey || !keyIsIdentity) {
                        method = keyMethod.toUpperCase(Locale.US);
                        String uri = attrs.get("URI");
                        if (uri != null) uri = substituteVariables(uri, variables);
                        if (uri == null) {
                            keyUri = null;
                        } else if (uri.startsWith("data:")) {
                            keyUri = uri;
                        } else {
                            keyUri = HlsHttp.resolveUrl(baseUrl, uri);
                        }
                        String ivHex = attrs.get("IV");
                        iv = ivHex != null ? parseHex(ivHex) : null;
                        keyIsIdentity = identityKey;
                    }
                } else if (line.startsWith("#EXT-X-MAP:")) {
                    Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-MAP:".length()));
                    String uri = attrs.get("URI");
                    if (uri == null || uri.isEmpty()) throw new IOException("EXT-X-MAP 缺少 URI");
                    mapUrl = HlsHttp.resolveUrl(baseUrl, substituteVariables(uri, variables));
                    String range = attrs.get("BYTERANGE");
                    if (range != null && !range.trim().isEmpty()) {
                        long[] parsed = parseByteRange(range, mapUrl, new HashMap<>());
                        mapRangeStart = parsed[0];
                        mapRangeLength = parsed[1];
                    } else {
                        mapRangeStart = 0;
                        mapRangeLength = 0;
                    }
                    fmp4 = true;
                } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                    pendingRange = line.substring("#EXT-X-BYTERANGE:".length()).trim();
                }
                continue;
            }
            String segmentUrl = HlsHttp.resolveUrl(baseUrl, substituteVariables(line, variables));
            long rangeStart = 0;
            long rangeLength = 0;
            if (pendingRange != null) {
                long[] parsed = parseByteRange(pendingRange, segmentUrl, nextRangeOffsets);
                rangeStart = parsed[0];
                rangeLength = parsed[1];
                pendingRange = null;
            }
            segments.add(new Segment(segmentUrl, method, keyUri, iv, mediaSequence + segments.size(),
                    rangeStart, rangeLength, mapUrl, mapRangeStart, mapRangeLength, pendingDuration));
            pendingDuration = 0;
        }
        return new Playlist(segments, fmp4);
    }

    static Variant selectBestVariant(String text, String baseUrl) throws IOException {
        Variant best = null;
        Map<String, String> variables = parseVariables(text, baseUrl);
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
            Map<String, String> attrs = parseAttributes(
                    line.substring("#EXT-X-STREAM-INF:".length()));
            long bandwidth = 0;
            String bandwidthText = attrs.get("BANDWIDTH");
            if (bandwidthText != null) {
                try {
                    bandwidth = Long.parseLong(bandwidthText.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            String resolution = attrs.get("RESOLUTION");
            for (int j = i + 1; j < lines.length; j++) {
                String candidate = lines[j].trim();
                if (candidate.isEmpty() || candidate.startsWith("#")) continue;
                if (best == null || bandwidth > best.bandwidth) {
                    best = new Variant(HlsHttp.resolveUrl(baseUrl, substituteVariables(candidate, variables)),
                            bandwidth, resolution);
                }
                break;
            }
        }
        return best;
    }

    private static Map<String, String> parseVariables(String text, String baseUrl) {
        Map<String, String> variables = new HashMap<>();
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (!line.startsWith("#EXT-X-DEFINE:")) continue;
            Map<String, String> attrs = parseAttributes(line.substring("#EXT-X-DEFINE:".length()));
            String name = attrs.get("NAME");
            if (name == null || name.isEmpty()) continue;
            String value = attrs.get("VALUE");
            if (value == null) {
                String queryParam = attrs.get("QUERYPARAM");
                if (queryParam != null) value = queryParamValue(baseUrl, queryParam);
            }
            if (value != null) variables.put(name, value);
        }
        return variables;
    }

    private static String queryParamValue(String url, String name) {
        try {
            String query = new URL(url).getQuery();
            if (query == null) return null;
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                if (key.equals(name)) {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String substituteVariables(String value, Map<String, String> variables) {
        if (value == null || variables.isEmpty() || !value.contains("{$")) return value;
        String result = value;
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            result = result.replace("{$" + entry.getKey() + "}", entry.getValue());
        }
        return result;
    }

    private static long[] parseByteRange(String spec, String url, Map<String, Long> nextOffsets)
            throws IOException {
        String value = spec.trim();
        int at = value.indexOf('@');
        long length;
        long start;
        try {
            if (at >= 0) {
                length = Long.parseLong(value.substring(0, at).trim());
                start = Long.parseLong(value.substring(at + 1).trim());
            } else {
                length = Long.parseLong(value);
                Long previous = nextOffsets.get(url);
                start = previous != null ? previous : 0L;
            }
        } catch (NumberFormatException e) {
            throw new IOException("BYTERANGE 格式不正确: " + spec);
        }
        if (length <= 0 || start < 0) throw new IOException("BYTERANGE 格式不正确: " + spec);
        nextOffsets.put(url, start + length);
        return new long[]{start, length};
    }

    private static Map<String, String> parseAttributes(String input) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
                current.append(c);
            } else if (c == ',' && !inQuotes) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) parts.add(current.toString());

        Map<String, String> attrs = new LinkedHashMap<>();
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim().toUpperCase(Locale.US);
            String value = part.substring(eq + 1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            attrs.put(name, value);
        }
        return attrs;
    }

    private static byte[] parseHex(String value) throws IOException {
        String hex = value.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
        if (hex.length() % 2 != 0) hex = "0" + hex;
        if (hex.isEmpty() || hex.length() > 32) throw new IOException("IV 长度不正确: " + value);
        byte[] result = new byte[16];
        int offset = 16 - hex.length() / 2;
        for (int i = 0; i < hex.length(); i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) throw new IOException("IV 格式不正确: " + value);
            result[offset + i / 2] = (byte) ((hi << 4) | lo);
        }
        return result;
    }
}
