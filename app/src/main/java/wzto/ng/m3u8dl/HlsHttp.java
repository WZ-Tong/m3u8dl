package wzto.ng.m3u8dl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

final class HlsHttp {

    private static final int MAX_REDIRECTS = 5;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$");
    private static final Pattern REQUEST_LINE = Pattern.compile(
            "(?i)^(GET|POST|HEAD|PUT|DELETE|OPTIONS|PATCH|TRACE|CONNECT)\\s+\\S+\\s+HTTP/\\S+$");

    static final class CookieJar {
        private final Map<String, String> cookies = new LinkedHashMap<>();

        synchronized void store(String setCookie) {
            if (setCookie == null) return;
            int semicolon = setCookie.indexOf(';');
            String pair = (semicolon >= 0 ? setCookie.substring(0, semicolon) : setCookie).trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) return;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (!name.isEmpty()) cookies.put(name, value);
        }

        synchronized String headerWith(String userCookie) {
            Map<String, String> merged = new LinkedHashMap<>();
            if (userCookie != null && !userCookie.trim().isEmpty()) {
                for (String part : userCookie.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq > 0) {
                        merged.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                    }
                }
            }
            merged.putAll(cookies);
            if (merged.isEmpty()) return null;
            StringBuilder builder = new StringBuilder();
            for (Map.Entry<String, String> entry : merged.entrySet()) {
                if (builder.length() > 0) builder.append("; ");
                builder.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return builder.toString();
        }
    }

    static final class Response {
        final byte[] body;
        final String contentDisposition;

        Response(byte[] body, String contentDisposition) {
            this.body = body;
            this.contentDisposition = contentDisposition;
        }
    }

    private HlsHttp() {
    }

    static Map<String, String> parseHeaders(String raw) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (raw == null) return headers;
        for (String line : raw.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith(":") || REQUEST_LINE.matcher(trimmed).matches()) {
                // 忽略浏览器复制请求头时附带的 HTTP/2 伪头部与请求行。
                continue;
            }
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("请求头格式错误（每行应为 名称: 值）：" + trimmed);
            }
            String name = trimmed.substring(0, colon).trim();
            String value = trimmed.substring(colon + 1).trim();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("请求头缺少名称：" + trimmed);
            }
            if (!HEADER_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("请求头名称格式错误：" + name);
            }
            headers.put(name, value);
        }
        return headers;
    }

    static void putDefaultHeader(Map<String, String> headers, String name, String value) {
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(name)) return;
        }
        headers.put(name, value);
    }

    static String resolveUrl(String baseUrl, String reference) throws IOException {
        try {
            return new URL(new URL(baseUrl), reference).toString();
        } catch (Exception e) {
            throw new IOException("无法解析资源地址: " + reference, e);
        }
    }

    static String decodeText(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        return text;
    }

    private static boolean isPlatformManagedHeader(String name) {
        return name.equalsIgnoreCase("Accept-Encoding")
                || name.equalsIgnoreCase("Host")
                || name.equalsIgnoreCase("Connection")
                || name.equalsIgnoreCase("Keep-Alive")
                || name.equalsIgnoreCase("Proxy-Connection")
                || name.equalsIgnoreCase("Transfer-Encoding")
                || name.equalsIgnoreCase("TE")
                || name.equalsIgnoreCase("Trailer")
                || name.equalsIgnoreCase("Upgrade")
                || name.equalsIgnoreCase("Content-Length");
    }

    static Response fetch(String url, Map<String, String> headers,
            long rangeStart, long rangeLength, CookieJar cookieJar) throws IOException {
        String current = url;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(current).openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setRequestMethod("GET");
                String userCookie = null;
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    String name = entry.getKey();
                    if (name.equalsIgnoreCase("Cookie")) {
                        userCookie = entry.getValue();
                        continue;
                    }
                    if (isPlatformManagedHeader(name)) continue;
                    try {
                        connection.setRequestProperty(name, entry.getValue());
                    } catch (RuntimeException ignored) {
                    }
                }
                String cookieHeader = cookieJar != null
                        ? cookieJar.headerWith(userCookie) : userCookie;
                if (cookieHeader != null && !cookieHeader.isEmpty()) {
                    try {
                        connection.setRequestProperty("Cookie", cookieHeader);
                    } catch (RuntimeException ignored) {
                    }
                }
                if (rangeLength > 0) {
                    long rangeEnd = rangeStart + rangeLength - 1;
                    connection.setRequestProperty("Range", "bytes=" + rangeStart + "-" + rangeEnd);
                }
                int code = connection.getResponseCode();
                if (cookieJar != null) {
                    Map<String, List<String>> responseHeaders = connection.getHeaderFields();
                    if (responseHeaders != null) {
                        for (Map.Entry<String, List<String>> entry : responseHeaders.entrySet()) {
                            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("Set-Cookie")
                                    && entry.getValue() != null) {
                                for (String value : entry.getValue()) cookieJar.store(value);
                            }
                        }
                    }
                }
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("重定向缺少 Location: " + current);
                    current = new URL(new URL(current), location).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK && code != 206) {
                    String message = "HTTP " + code;
                    try (InputStream errorStream = connection.getErrorStream()) {
                        if (errorStream != null) {
                            String errorText = new String(readAll(errorStream), StandardCharsets.UTF_8)
                                    .trim().replaceAll("\\s+", " ");
                            if (!errorText.isEmpty()) {
                                if (errorText.length() > 120) {
                                    errorText = errorText.substring(0, 120) + "…";
                                }
                                message += " " + errorText;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    throw new IOException(message + " (" + current + ")");
                }
                String contentDisposition = connection.getHeaderField("Content-Disposition");
                byte[] body;
                try (InputStream input = connection.getInputStream()) {
                    body = readAll(input);
                }
                if (rangeLength > 0 && code == HttpURLConnection.HTTP_OK) {
                    if (rangeStart + rangeLength > body.length) {
                        throw new IOException("服务器未支持 Range 且返回内容长度不足");
                    }
                    byte[] sliced = new byte[(int) rangeLength];
                    System.arraycopy(body, (int) rangeStart, sliced, 0, (int) rangeLength);
                    body = sliced;
                }
                return new Response(body, contentDisposition);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("请求失败: " + ErrorMessages.describe(e), e);
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        throw new IOException("重定向次数过多: " + url);
    }

    static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
