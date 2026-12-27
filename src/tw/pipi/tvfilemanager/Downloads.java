package tw.pipi.tvfilemanager;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/** HTTP/HTTPS download engine with pause/resume (Range), persistence and progress callbacks. */
public class Downloads {
    public static final int WAITING = 0, DOWNLOADING = 1, PAUSED = 2, DONE = 3, FAILED = 4;

    public static class Task {
        public long id;
        public String url, name, path, error = "";
        public long total = -1, done = 0, speed = 0;
        public int status = WAITING;
        volatile boolean pauseRequested = false;
        volatile boolean cancelRequested = false;
        Thread thread;

        public String statusText() {
            switch (status) {
                case DOWNLOADING: return "下载中 " + (total > 0 ? (done * 100 / total) + "%" : Util.fmtSize(done))
                        + (speed > 0 ? " · " + Util.fmtSize(speed) + "/s" : "");
                case PAUSED: return "已暂停 " + Util.fmtSize(done) + (total > 0 ? " / " + Util.fmtSize(total) : "");
                case DONE: return "已完成 · " + Util.fmtSize(done);
                case FAILED: return "失败：" + error;
                default: return "等待中";
            }
        }
    }

    public interface Listener { void onChanged(); }

    private static Downloads instance;
    private final Context ctx;
    private final List<Task> tasks = Collections.synchronizedList(new ArrayList<Task>());
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();

    private Downloads(Context c) { ctx = c.getApplicationContext(); }

    public static synchronized Downloads get(Context c) {
        if (instance == null) instance = new Downloads(c);
        return instance;
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    private void notifyChanged() { for (Listener l : listeners) l.onChanged(); }

    public List<Task> tasks() {
        synchronized (tasks) { return new ArrayList<>(tasks); }
    }

    public boolean hasActive() {
        synchronized (tasks) {
            for (Task t : tasks) if (t.status == DOWNLOADING || t.status == WAITING) return true;
        }
        return false;
    }

    public synchronized void load() {
        try {
            File f = new File(ctx.getFilesDir(), "downloads.json");
            if (!f.exists()) return;
            byte[] data = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0, n;
                while ((n = in.read(data, off, data.length - off)) > 0) off += n;
            }
            JSONArray arr = new JSONArray(new String(data, "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Task t = new Task();
                t.id = o.optLong("id");
                t.url = o.optString("url");
                t.name = o.optString("name");
                t.path = o.optString("path");
                t.total = o.optLong("total", -1);
                t.done = o.optLong("done");
                t.status = o.optInt("status");
                if (t.status == DOWNLOADING || t.status == WAITING) t.status = PAUSED;
                File part = new File(t.path + ".part");
                if (part.exists()) t.done = part.length();
                tasks.add(t);
            }
        } catch (Exception ignored) {}
    }

    private synchronized void save() {
        try {
            JSONArray arr = new JSONArray();
            synchronized (tasks) {
                for (Task t : tasks) {
                    JSONObject o = new JSONObject();
                    o.put("id", t.id); o.put("url", t.url); o.put("name", t.name);
                    o.put("path", t.path); o.put("total", t.total); o.put("done", t.done);
                    o.put("status", t.status);
                    arr.put(o);
                }
            }
            File f = new File(ctx.getFilesDir(), "downloads.json");
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(arr.toString().getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    public Task add(String url) {
        url = url.trim();
        String name = guessName(url);
        File dir = Util.downloadDir(ctx);
        File dst = Util.uniqueFile(dir, name);
        Task t = new Task();
        t.id = System.currentTimeMillis();
        t.url = url;
        t.name = dst.getName();
        t.path = dst.getAbsolutePath();
        tasks.add(0, t);
        save();
        start(t);
        notifyChanged();
        return t;
    }

    private String guessName(String url) {
        try {
            String path = Uri.parse(url).getLastPathSegment();
            if (path != null && path.contains(".")) return Util.sanitize(URLDecoder.decode(path, "UTF-8"));
        } catch (Exception ignored) {}
        return "download_" + System.currentTimeMillis();
    }

    public void start(final Task t) {
        if (t.thread != null && t.thread.isAlive()) return;
        t.pauseRequested = false;
        t.cancelRequested = false;
        t.status = WAITING;
        TransferService.start(ctx, "正在下载：" + t.name);
        t.thread = new Thread(() -> run(t), "download-" + t.id);
        t.thread.setDaemon(true);
        t.thread.start();
        notifyChanged();
    }

    public void pause(Task t) {
        t.pauseRequested = true;
        if (t.thread == null || !t.thread.isAlive()) {
            t.status = PAUSED; save(); notifyChanged();
        }
    }

    public void delete(Task t, boolean deleteFile) {
        t.cancelRequested = true;
        t.pauseRequested = true;
        tasks.remove(t);
        if (deleteFile) {
            new File(t.path).delete();
            new File(t.path + ".part").delete();
        }
        save();
        notifyChanged();
        TransferService.maybeStop(ctx);
    }

    public void clearFinished() {
        synchronized (tasks) {
            List<Task> keep = new ArrayList<>();
            for (Task t : tasks) if (t.status != DONE && t.status != FAILED) keep.add(t);
            tasks.clear(); tasks.addAll(keep);
        }
        save(); notifyChanged();
    }

    private void run(Task t) {
        File part = new File(t.path + ".part");
        HttpURLConnection conn = null;
        try {
            t.status = DOWNLOADING;
            t.error = "";
            notifyChanged();
            long existing = part.exists() ? part.length() : 0;
            URL url = new URL(t.url);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) TVFileManager/3.0");
            if (existing > 0) conn.setRequestProperty("Range", "bytes=" + existing + "-");
            int code = conn.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            boolean append = existing > 0 && code == 206;
            if (!append) existing = 0;
            long len = conn.getContentLengthLong();
            t.total = len > 0 ? existing + len : -1;
            // Better filename from Content-Disposition
            String cd = conn.getHeaderField("Content-Disposition");
            if (cd != null && existing == 0 && t.done == 0) {
                String fn = parseDisposition(cd);
                if (fn != null && !fn.isEmpty()) {
                    File dir = new File(t.path).getParentFile();
                    File dst = Util.uniqueFile(dir, Util.sanitize(fn));
                    t.name = dst.getName();
                    t.path = dst.getAbsolutePath();
                    part = new File(t.path + ".part");
                }
            }
            t.done = existing;
            try (BufferedInputStream in = new BufferedInputStream(conn.getInputStream());
                 RandomAccessFile out = new RandomAccessFile(part, "rw")) {
                out.seek(existing);
                byte[] buf = new byte[128 * 1024];
                int n;
                long lastTime = System.currentTimeMillis(), lastDone = t.done, lastNotify = 0;
                while ((n = in.read(buf)) > 0) {
                    if (t.cancelRequested) return;
                    if (t.pauseRequested) {
                        t.status = PAUSED;
                        t.speed = 0;
                        save(); notifyChanged();
                        TransferService.maybeStop(ctx);
                        return;
                    }
                    out.write(buf, 0, n);
                    t.done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastTime >= 1000) {
                        t.speed = (t.done - lastDone) * 1000 / Math.max(1, now - lastTime);
                        lastTime = now; lastDone = t.done;
                    }
                    if (now - lastNotify > 500) { lastNotify = now; notifyChanged(); }
                }
            }
            File dst = new File(t.path);
            if (dst.exists()) dst.delete();
            if (!part.renameTo(dst)) throw new Exception("保存文件失败");
            t.status = DONE;
            t.speed = 0;
            if (t.total < 0) t.total = t.done;
            save(); notifyChanged();
        } catch (Exception e) {
            if (!t.cancelRequested) {
                t.status = t.pauseRequested ? PAUSED : FAILED;
                t.error = e.getMessage() != null ? e.getMessage() : e.toString();
                t.speed = 0;
                save(); notifyChanged();
            }
        } finally {
            if (conn != null) conn.disconnect();
            TransferService.maybeStop(ctx);
        }
    }

    private String parseDisposition(String cd) {
        try {
            String lower = cd.toLowerCase();
            int i = lower.indexOf("filename*=");
            if (i >= 0) {
                String v = cd.substring(i + 10).trim();
                int semi = v.indexOf(';');
                if (semi > 0) v = v.substring(0, semi);
                v = v.replaceAll("^\"|\"$", "");
                int q = v.indexOf("''");
                if (q >= 0) v = v.substring(q + 2);
                return URLDecoder.decode(v, "UTF-8");
            }
            i = lower.indexOf("filename=");
            if (i >= 0) {
                String v = cd.substring(i + 9).trim();
                int semi = v.indexOf(';');
                if (semi > 0) v = v.substring(0, semi);
                v = v.replaceAll("^\"|\"$", "");
                try { return new String(v.getBytes("ISO-8859-1"), "UTF-8"); }
                catch (Exception e) { return v; }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
