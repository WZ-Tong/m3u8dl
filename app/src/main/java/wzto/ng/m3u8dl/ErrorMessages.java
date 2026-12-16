package wzto.ng.m3u8dl;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

import javax.net.ssl.SSLException;

final class ErrorMessages {

    private static final Pattern OBJECT_HASH = Pattern.compile("^[A-Za-z0-9_.$]+@[0-9A-Za-z_]+$");

    private ErrorMessages() {
    }

    static String describe(Throwable error) {
        if (error == null) return "未知错误";
        Throwable candidate = error;
        for (int depth = 0; depth < 4 && candidate != null; depth++) {
            String mapped = mapKnown(candidate);
            if (mapped != null) return mapped;
            String message = candidate.getMessage();
            if (!isOpaque(message)) return sanitize(message);
            Throwable cause = candidate.getCause();
            if (cause == candidate) break;
            candidate = cause;
        }
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String mapped = mapKnown(root);
        if (mapped != null) return mapped;
        if (root instanceof SocketException) return "网络连接中断";
        if (root instanceof IOException) return "网络读取失败";
        String type = root.getClass().getSimpleName();
        return type.isEmpty() ? "未知错误" : type;
    }

    private static boolean isOpaque(String message) {
        if (message == null) return true;
        String trimmed = message.trim();
        return trimmed.isEmpty()
                || trimmed.equalsIgnoreCase("null")
                || OBJECT_HASH.matcher(trimmed).matches();
    }

    private static String mapKnown(Throwable throwable) {
        if (throwable instanceof SocketTimeoutException) return "网络请求超时";
        if (throwable instanceof UnknownHostException) {
            String host = throwable.getMessage();
            return isOpaque(host) ? "无法解析域名" : "无法解析域名: " + host.trim();
        }
        if (throwable instanceof NoRouteToHostException) return "网络不可达";
        if (throwable instanceof ConnectException) return "连接失败（目标拒绝连接或网络不可达）";
        if (throwable instanceof SSLException) return "TLS 握手或证书校验失败";
        if (throwable instanceof IOException || throwable instanceof SocketException) {
            String message = throwable.getMessage();
            if (message == null || isOpaque(message)) return null;
            String lower = message.toLowerCase(Locale.US);
            if (lower.contains("connection reset") || lower.contains("broken pipe")
                    || lower.contains("unexpected end of stream") || lower.contains("stream was reset")
                    || lower.contains("socket closed") || lower.contains("connection abort")
                    || lower.contains("recv failure") || lower.contains("eof")) {
                return "连接被中断（服务器或网络重置了连接）";
            }
            if (lower.contains("timeout") || lower.contains("timed out")) return "网络请求超时";
            if (lower.contains("unable to resolve host") || lower.contains("unknown host")) {
                return "无法解析域名";
            }
            if (lower.contains("connection refused")) return "连接被拒绝";
            if (lower.contains("cleartext")) return "明文 HTTP 请求被系统拦截";
            if (lower.contains("certificate") || lower.contains("ssl") || lower.contains("trust anchor")) {
                return "TLS 握手或证书校验失败";
            }
        }
        return null;
    }

    private static String sanitize(String message) {
        String trimmed = message.trim();
        if (trimmed.length() > 200) trimmed = trimmed.substring(0, 200) + "…";
        return trimmed;
    }
}
