package wzto.ng.m3u8dl;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class DownloadJobStore {

    private static final String JOB_FILE = "download_job.json";
    private static final String JOB_TMP_FILE = "download_job.tmp";
    private static final String PART_FILE = "download.part";

    static final class State {
        String url = "";
        String outputName = "";
        int totalSegments;
        int writtenSegments;
        long writtenBytes;
        String mapKey = "";
        List<Long> offsets;
        Set<Integer> skipped = new HashSet<>();
    }

    private DownloadJobStore() {
    }

    static File partFile(Context context) {
        return new File(context.getFilesDir(), PART_FILE);
    }

    static State load(Context context) {
        File file = new File(context.getFilesDir(), JOB_FILE);
        if (!file.isFile()) return null;
        try {
            String text = new String(readSmallFile(file), StandardCharsets.UTF_8);
            JSONObject json = new JSONObject(text);
            State state = new State();
            state.url = json.optString("url", "");
            state.outputName = json.optString("outputName", "");
            state.totalSegments = json.optInt("totalSegments", 0);
            state.writtenSegments = json.optInt("writtenSegments", 0);
            state.writtenBytes = json.optLong("writtenBytes", 0);
            state.mapKey = json.optString("mapKey", "");
            JSONArray offsetsArray = json.optJSONArray("offsets");
            if (offsetsArray != null) {
                List<Long> offsets = new ArrayList<>();
                for (int i = 0; i < offsetsArray.length(); i++) {
                    offsets.add(offsetsArray.optLong(i));
                }
                state.offsets = offsets;
            }
            JSONArray skippedArray = json.optJSONArray("skipped");
            if (skippedArray != null) {
                for (int i = 0; i < skippedArray.length(); i++) {
                    state.skipped.add(skippedArray.optInt(i));
                }
            }
            return state;
        } catch (Exception e) {
            return null;
        }
    }

    static void save(Context context, State state) {
        try {
            JSONObject json = new JSONObject();
            json.put("url", state.url);
            json.put("outputName", state.outputName);
            json.put("totalSegments", state.totalSegments);
            json.put("writtenSegments", state.writtenSegments);
            json.put("writtenBytes", state.writtenBytes);
            json.put("mapKey", state.mapKey);
            if (state.offsets != null) {
                JSONArray offsets = new JSONArray();
                for (Long offset : state.offsets) offsets.put(offset.longValue());
                json.put("offsets", offsets);
            }
            JSONArray skipped = new JSONArray();
            for (Integer index : state.skipped) skipped.put(index.intValue());
            json.put("skipped", skipped);
            byte[] data = json.toString().getBytes(StandardCharsets.UTF_8);
            File target = new File(context.getFilesDir(), JOB_FILE);
            File temp = new File(context.getFilesDir(), JOB_TMP_FILE);
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(data);
                out.getFD().sync();
            }
            if (target.exists() && !target.delete()) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(data);
                }
                temp.delete();
                return;
            }
            if (!temp.renameTo(target)) {
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(data);
                }
                temp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    static void clear(Context context) {
        try {
            new File(context.getFilesDir(), JOB_FILE).delete();
        } catch (Exception ignored) {
        }
        try {
            new File(context.getFilesDir(), JOB_TMP_FILE).delete();
        } catch (Exception ignored) {
        }
        try {
            partFile(context).delete();
        } catch (Exception ignored) {
        }
    }

    static String pendingSummary(Context context) {
        State state = load(context);
        if (state == null || state.totalSegments <= 0) return null;
        if (!partFile(context).isFile()) return null;
        return state.writtenSegments + " / " + state.totalSegments;
    }

    static void truncate(File file, long length) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.setLength(length);
        }
    }

    private static byte[] readSmallFile(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            return HlsHttp.readAll(input);
        }
    }
}
