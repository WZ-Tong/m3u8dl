package wzto.ng.m3u8dl;

import java.net.URL;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class FileNameResolver {

    private static final Pattern INVALID_NAME_CHARS = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    private FileNameResolver() {
    }

    static String deriveFileName(String url, String contentDisposition, String customName) {
        if (customName != null && !customName.trim().isEmpty()) {
            String custom = customName.trim().replaceAll("(?i)\\.(m3u8|ts|mp4)$", "").trim();
            String sanitized = sanitizeName(custom);
            if (!sanitized.isEmpty()) return sanitized;
        }
        try {
            URL parsed = new URL(url);
            String query = parsed.getQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0 && "title".equals(pair.substring(0, eq))) {
                        String title = URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                        String sanitized = sanitizeName(title);
                        if (!sanitized.isEmpty()) return sanitized;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        String headerName = fileNameFromContentDisposition(contentDisposition);
        if (headerName != null) {
            String sanitized = sanitizeName(headerName.replaceAll("(?i)\\.m3u8$", "").trim());
            if (!sanitized.isEmpty()) return sanitized;
        }
        try {
            URL parsed = new URL(url);
            String path = parsed.getPath();
            if (path != null) {
                String base = path.substring(path.lastIndexOf('/') + 1);
                base = URLDecoder.decode(base, "UTF-8");
                base = base.replaceAll("(?i)\\.m3u8$", "").trim();
                String sanitized = sanitizeName(base);
                if (!sanitized.isEmpty()) return sanitized;
            }
        } catch (Exception ignored) {
        }
        return "m3u8_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private static String fileNameFromContentDisposition(String header) {
        if (header == null || header.trim().isEmpty()) return null;
        Matcher star = Pattern.compile("filename\\*\\s*=\\s*([^;]+)", Pattern.CASE_INSENSITIVE)
                .matcher(header);
        if (star.find()) {
            String value = star.group(1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            int marker = value.indexOf("''");
            if (marker >= 0) value = value.substring(marker + 2);
            try {
                String decoded = URLDecoder.decode(value, "UTF-8").trim();
                if (!decoded.isEmpty()) return decoded;
            } catch (Exception ignored) {
            }
        }
        Matcher quoted = Pattern.compile("filename\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE)
                .matcher(header);
        if (quoted.find()) return quoted.group(1).trim();
        Matcher plain = Pattern.compile("filename\\s*=\\s*([^;\\s]+)", Pattern.CASE_INSENSITIVE)
                .matcher(header);
        if (plain.find()) return plain.group(1).trim();
        return null;
    }

    private static String sanitizeName(String name) {
        String sanitized = INVALID_NAME_CHARS.matcher(name).replaceAll("_");
        sanitized = sanitized.replaceAll("[.\\s]+$", "").trim();
        if (sanitized.length() > 80) sanitized = sanitized.substring(0, 80).trim();
        return sanitized;
    }
}
