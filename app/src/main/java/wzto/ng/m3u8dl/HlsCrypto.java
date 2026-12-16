package wzto.ng.m3u8dl;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class HlsCrypto {

    private HlsCrypto() {
    }

    static byte[] parseKeyMaterial(String input, String label) {
        String value = input.trim().replaceAll("\\s+", "");
        if (value.isEmpty()) throw new IllegalArgumentException(label + "不能为空");
        if (value.matches("(?i)^(0x)?[0-9a-f]{32}$")) {
            String hex = value.substring(value.length() - 32);
            byte[] result = new byte[16];
            for (int i = 0; i < 16; i++) {
                result[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return result;
        }
        byte[] decoded = null;
        try {
            decoded = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException standardFailed) {
            try {
                decoded = Base64.getUrlDecoder().decode(value);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (decoded != null && decoded.length == 16) return decoded;
        throw new IllegalArgumentException(label + "格式无效：需要 16 字节的 Hex（32 位）或 Base64");
    }

    static byte[] decodeDataUri(String uri) throws IOException {
        int comma = uri.indexOf(',');
        if (comma < 0) throw new IOException("无法解析内嵌 KEY 数据");
        String meta = uri.substring(5, comma).toLowerCase(Locale.US);
        String data = uri.substring(comma + 1);
        try {
            if (meta.contains(";base64")) {
                return Base64.getMimeDecoder().decode(data);
            }
            return URLDecoder.decode(data, "UTF-8").getBytes(StandardCharsets.ISO_8859_1);
        } catch (Exception e) {
            throw new IOException("无法解析内嵌 KEY 数据", e);
        }
    }

    static byte[] decryptAes128(byte[] data, byte[] key, byte[] iv) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(data);
    }

    static byte[] sequenceIv(long sequence) {
        byte[] iv = new byte[16];
        for (int i = 15; i >= 0 && sequence != 0; i--) {
            iv[i] = (byte) (sequence & 0xff);
            sequence >>>= 8;
        }
        return iv;
    }
}
