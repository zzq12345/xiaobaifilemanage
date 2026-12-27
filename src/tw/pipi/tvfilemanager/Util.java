package tw.pipi.tvfilemanager;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.text.format.Formatter;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Util {
    private Util() {}

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    public static String fmtSize(long s) {
        if (s < 0) return "未知";
        if (s < 1024) return s + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = s;
        int i = -1;
        do { v /= 1024.0; i++; } while (v >= 1024 && i < u.length - 1);
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, u[i]);
    }

    public static String fmtDate(long t) {
        if (t <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(t));
    }

    public static String fmtDuration(long ms) {
        long sec = Math.max(0, ms / 1000);
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String ext(String name) {
        if (name == null) return "";
        int i = name.lastIndexOf('.');
        if (i < 0 || i == name.length() - 1) return "";
        return name.substring(i + 1).toLowerCase(Locale.US);
    }

    public static boolean isImage(File f) { return isImageName(f.getName()); }
    public static boolean isImageName(String n) {
        String e = ext(n);
        return e.equals("jpg") || e.equals("jpeg") || e.equals("png") || e.equals("gif")
                || e.equals("bmp") || e.equals("webp") || e.equals("heic") || e.equals("heif");
    }
    public static boolean isVideo(File f) { return isVideoName(f.getName()); }
    public static boolean isVideoName(String n) {
        String e = ext(n);
        return e.equals("mp4") || e.equals("mkv") || e.equals("avi") || e.equals("mov")
                || e.equals("wmv") || e.equals("flv") || e.equals("webm") || e.equals("ts")
                || e.equals("m2ts") || e.equals("rmvb") || e.equals("rm") || e.equals("3gp")
                || e.equals("mpg") || e.equals("mpeg") || e.equals("m4v");
    }
    public static boolean isAudio(File f) { return isAudioName(f.getName()); }
    public static boolean isAudioName(String n) {
        String e = ext(n);
        return e.equals("mp3") || e.equals("aac") || e.equals("flac") || e.equals("wav")
                || e.equals("ogg") || e.equals("m4a") || e.equals("wma") || e.equals("mid")
                || e.equals("midi") || e.equals("opus") || e.equals("ape");
    }
    public static boolean isApk(File f) { return ext(f.getName()).equals("apk"); }
    public static boolean isText(File f) {
        String e = ext(f.getName());
        return e.equals("txt") || e.equals("log") || e.equals("md") || e.equals("json")
                || e.equals("xml") || e.equals("srt") || e.equals("ini") || e.equals("csv")
                || e.equals("html") || e.equals("htm") || e.equals("properties");
    }
    public static boolean isArchive(File f) {
        String e = ext(f.getName());
        return e.equals("zip") || e.equals("jar") || e.equals("apk") || e.equals("gpk");
    }

    public static String mime(String name) {
        String e = ext(name);
        if (isImageName(name)) return e.equals("jpg") ? "image/jpeg" : "image/" + e;
        if (isVideoName(name)) return "video/*";
        if (isAudioName(name)) return "audio/*";
        if (e.equals("apk")) return "application/vnd.android.package-archive";
        if (e.equals("pdf")) return "application/pdf";
        if (e.equals("zip")) return "application/zip";
        if (e.equals("txt") || e.equals("log") || e.equals("md")) return "text/plain";
        if (e.equals("html") || e.equals("htm")) return "text/html";
        if (e.equals("doc") || e.equals("docx")) return "application/msword";
        if (e.equals("xls") || e.equals("xlsx")) return "application/vnd.ms-excel";
        if (e.equals("ppt") || e.equals("pptx")) return "application/vnd.ms-powerpoint";
        return "*/*";
    }

    public static String iconFor(File f) {
        if (f.isDirectory()) return "📁";
        if (isImage(f)) return "🖼";
        if (isVideo(f)) return "🎬";
        if (isAudio(f)) return "🎵";
        if (isApk(f)) return "📦";
        if (isArchive(f)) return "🗜";
        if (isText(f)) return "📄";
        String e = ext(f.getName());
        if (e.equals("pdf")) return "📕";
        if (e.equals("doc") || e.equals("docx")) return "📘";
        if (e.equals("xls") || e.equals("xlsx")) return "📗";
        if (e.equals("ppt") || e.equals("pptx")) return "📙";
        if (e.equals("torrent")) return "🧲";
        return "📄";
    }

    public static long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirSize(k);
        return total;
    }

    public static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        return f.delete();
    }

    public interface Progress {
        void onProgress(long done, long total, String name);
        boolean isCancelled();
    }

    public static void copyFile(File src, File dst, Progress p) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = new BufferedInputStream(new FileInputStream(src));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            byte[] buf = new byte[128 * 1024];
            long done = 0, total = src.length();
            int n;
            while ((n = in.read(buf)) > 0) {
                if (p != null && p.isCancelled()) throw new IOException("已取消");
                out.write(buf, 0, n);
                done += n;
                if (p != null) p.onProgress(done, total, src.getName());
            }
        }
        dst.setLastModified(src.lastModified());
    }

    public static void copyRecursive(File src, File dst, Progress p) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyRecursive(k, new File(dst, k.getName()), p);
        } else {
            copyFile(src, dst, p);
        }
    }

    public static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        String base = name, e = "";
        int i = name.lastIndexOf('.');
        if (i > 0) { base = name.substring(0, i); e = name.substring(i); }
        for (int n = 1; n < 10000; n++) {
            f = new File(dir, base + " (" + n + ")" + e);
            if (!f.exists()) return f;
        }
        return f;
    }

    public static String sanitize(String name) {
        if (name == null) return "file";
        String n = new File(name.replace('\\', '/')).getName();
        n = n.replaceAll("[\\/:*?\"<>|]", "_").trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) n = "file";
        return n;
    }

    public static File externalRoot() {
        File f = Environment.getExternalStorageDirectory();
        return f != null ? f : new File("/sdcard");
    }

    public static File downloadDir(Context c) {
        String p = prefs(c).getString("download_dir", "");
        File d;
        if (p != null && !p.isEmpty()) d = new File(p);
        else d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TVFileManager");
        if (!d.exists()) d.mkdirs();
        if (!d.exists() || !d.canWrite()) {
            d = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "TVFileManager");
            if (!d.exists()) d.mkdirs();
        }
        return d;
    }

    public static File uploadDir(Context c) {
        File d = new File(downloadDir(c), "Upload");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static String localIp(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.getConnectionInfo() != null) {
                int ip = wm.getConnectionInfo().getIpAddress();
                if (ip != 0) return Formatter.formatIpAddress(ip);
            }
        } catch (Exception ignored) {}
        try {
            List<NetworkInterface> ifs = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : ifs) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return "127.0.0.1";
    }

    public static Bitmap qr(String text, int size) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 1);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++)
                    bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    public static List<File> volumes(Context c) {
        List<File> out = new ArrayList<>();
        addVolume(out, externalRoot());
        try {
            File[] dirs = c.getExternalFilesDirs(null);
            if (dirs != null) for (File d : dirs) {
                if (d == null) continue;
                // /storage/XXXX/Android/data/pkg/files -> /storage/XXXX
                String p = d.getAbsolutePath();
                int i = p.indexOf("/Android/");
                if (i > 0) addVolume(out, new File(p.substring(0, i)));
            }
        } catch (Exception ignored) {}
        File storage = new File("/storage");
        File[] kids = storage.listFiles();
        if (kids != null) for (File k : kids) {
            if (k.isDirectory() && !k.getName().equals("emulated") && !k.getName().equals("self"))
                addVolume(out, k);
        }
        addVolume(out, new File("/storage/emulated/0"));
        return out;
    }

    private static void addVolume(List<File> out, File f) {
        try {
            if (f == null || !f.exists()) return;
            String canon = f.getCanonicalPath();
            for (File e : out) if (e.getCanonicalPath().equals(canon)) return;
            out.add(f);
        } catch (Exception ignored) {}
    }
}
