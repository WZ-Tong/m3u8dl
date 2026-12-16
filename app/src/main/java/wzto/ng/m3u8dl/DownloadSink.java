package wzto.ng.m3u8dl;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class DownloadSink {

    private final ContentResolver resolver;
    private final Uri uri;
    private final OutputStream output;
    private boolean closed;

    private DownloadSink(ContentResolver resolver, Uri uri, OutputStream output) {
        this.resolver = resolver;
        this.uri = uri;
        this.output = output;
    }

    static DownloadSink create(ContentResolver resolver, String displayName, String mimeType)
            throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("无法在 Download 目录创建文件");
        OutputStream output;
        try {
            output = resolver.openOutputStream(uri);
        } catch (Exception e) {
            resolver.delete(uri, null, null);
            throw new IOException("无法写入 Download 目录", e);
        }
        if (output == null) {
            resolver.delete(uri, null, null);
            throw new IOException("无法写入 Download 目录");
        }
        return new DownloadSink(resolver, uri, output);
    }

    Uri uri() {
        return uri;
    }

    void write(byte[] data, int offset, int length) throws IOException {
        output.write(data, offset, length);
    }

    void copyFrom(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
    }

    void finish() throws IOException {
        close();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
    }

    void abort() {
        if (!closed) {
            try {
                output.close();
            } catch (Exception ignored) {
            }
            closed = true;
        }
        try {
            resolver.delete(uri, null, null);
        } catch (Exception ignored) {
        }
    }

    private void close() throws IOException {
        if (!closed) {
            closed = true;
            output.close();
        }
    }

    static String queryDisplayName(ContentResolver resolver, Uri uri, String fallback) {
        try (Cursor cursor = resolver.query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
