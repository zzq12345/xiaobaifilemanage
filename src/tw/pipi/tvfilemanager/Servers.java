package tw.pipi.tvfilemanager;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * LAN services replacing the original app's cloud-backed features with local equivalents:
 *  - HTTP fast-transfer upload / file download / remote-download submission / multi-screen push / web remote
 *  - FTP shared-disk server
 * Access is protected by a short code shown on the TV (HTTP) and username/password (FTP).
 */
public class Servers {
    public interface Callback {
        void onUpload(File f);
        void onPushText(String text);
        void onRemoteKey(String key);
    }

    public static volatile Callback callback;

    private static HttpServer http;
    private static FtpServer ftp;

    public static synchronized boolean httpRunning() { return http != null && http.running; }
    public static synchronized boolean ftpRunning() { return ftp != null && ftp.running; }
    public static synchronized int httpPort(Context c) { return Util.prefs(c).getInt("http_port", 8080); }
    public static synchronized int ftpPort(Context c) { return Util.prefs(c).getInt("ftp_port", 2121); }

    public static String accessCode(Context c) {
        SharedPreferences p = Util.prefs(c);
        String code = p.getString("access_code", "");
        if (code == null || code.isEmpty()) {
            code = String.format(Locale.US, "%04d", new Random().nextInt(10000));
            p.edit().putString("access_code", code).apply();
        }
        return code;
    }

    public static synchronized void startHttp(Context c) throws IOException {
        if (httpRunning()) return;
        http = new HttpServer(c.getApplicationContext(), httpPort(c));
        http.start();
        Util.prefs(c).edit().putBoolean("http_enabled", true).apply();
        TransferService.start(c, "快速传输服务运行中 http://" + Util.localIp(c) + ":" + httpPort(c));
    }

    public static synchronized void stopHttp(Context c) {
        if (http != null) http.stop();
        http = null;
        Util.prefs(c).edit().putBoolean("http_enabled", false).apply();
        TransferService.maybeStop(c);
    }

    public static synchronized void startFtp(Context c) throws IOException {
        if (ftpRunning()) return;
        ftp = new FtpServer(c.getApplicationContext(), ftpPort(c));
        ftp.start();
        Util.prefs(c).edit().putBoolean("ftp_enabled", true).apply();
        TransferService.start(c, "共享磁盘 FTP 运行中 ftp://" + Util.localIp(c) + ":" + ftpPort(c));
    }

    public static synchronized void stopFtp(Context c) {
        if (ftp != null) ftp.stop();
        ftp = null;
        Util.prefs(c).edit().putBoolean("ftp_enabled", false).apply();
        TransferService.maybeStop(c);
    }

    // ---------------------------------------------------------------- HTTP
    static class HttpServer {
        final Context ctx;
        final int port;
        volatile boolean running = false;
        ServerSocket server;
        ExecutorService pool = Executors.newCachedThreadPool();

        HttpServer(Context c, int p) { ctx = c; port = p; }

        void start() throws IOException {
            server = new ServerSocket(port);
            running = true;
            Thread t = new Thread(() -> {
                while (running) {
                    try {
                        Socket s = server.accept();
                        pool.execute(() -> handle(s));
                    } catch (IOException e) {
                        if (running) { /* transient */ }
                    }
                }
            }, "http-server");
            t.setDaemon(true);
            t.start();
        }

        void stop() {
            running = false;
            try { if (server != null) server.close(); } catch (Exception ignored) {}
            pool.shutdownNow();
        }

        boolean checkCode(Map<String, String> q) {
            String code = Util.prefs(ctx).getString("access_code", "");
            if (code == null || code.isEmpty()) return true;
            return code.equals(q.get("code"));
        }

        void handle(Socket s) {
            try {
                s.setSoTimeout(120000);
                BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                OutputStream out = new BufferedOutputStream(s.getOutputStream());
                String requestLine = readLine(in);
                if (requestLine == null) { s.close(); return; }
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) { s.close(); return; }
                String method = parts[0];
                String rawPath = parts[1];
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int i = line.indexOf(':');
                    if (i > 0) headers.put(line.substring(0, i).trim().toLowerCase(Locale.US),
                            line.substring(i + 1).trim());
                }
                String path = rawPath;
                Map<String, String> query = new HashMap<>();
                int qi = rawPath.indexOf('?');
                if (qi >= 0) {
                    path = rawPath.substring(0, qi);
                    parseParams(rawPath.substring(qi + 1), query);
                }
                long contentLength = 0;
                try { contentLength = Long.parseLong(headers.getOrDefault("content-length", "0")); }
                catch (Exception ignored) {}

                if (!checkCode(query)) {
                    sendHtml(out, 403, page("需要访问码",
                            "<h2>请输入电视上显示的访问码</h2><form method='get'>"
                            + "<input name='code' inputmode='numeric' placeholder='访问码' style='font-size:20px;padding:10px'>"
                            + "<button style='font-size:20px;padding:10px 24px'>进入</button></form>"));
                    s.close(); return;
                }
                String code = query.getOrDefault("code", "");

                if (method.equals("POST") && path.equals("/upload")) {
                    String ct = headers.getOrDefault("content-type", "");
                    File saved = receiveMultipart(in, ct, contentLength);
                    if (saved != null && callback != null) callback.onUpload(saved);
                    sendHtml(out, 200, page("上传完成",
                            "<h2>✅ 文件接收成功</h2><p>" + Util.escapeHtml(saved != null ? saved.getName() : "")
                            + "</p><p><a href='/?code=" + code + "'>继续上传</a></p>"));
                } else if (method.equals("POST") && (path.equals("/download-task") || path.equals("/push"))) {
                    String body = readBody(in, contentLength);
                    Map<String, String> form = new HashMap<>();
                    parseParams(body, form);
                    String url = form.getOrDefault("url", "").trim();
                    String text = form.getOrDefault("text", "").trim();
                    String msg = "已提交";
                    if (!url.isEmpty()) {
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            Downloads.get(ctx).add(url);
                            msg = "下载任务已添加到电视";
                        } else {
                            msg = "仅支持 http/https 链接（BT/磁力需要专用下载内核）";
                        }
                    }
                    if (!text.isEmpty()) {
                        Util.prefs(ctx).edit().putString("last_push_text", text).apply();
                        if (callback != null) callback.onPushText(text);
                        msg = "已推送到电视";
                    }
                    sendHtml(out, 200, page("完成", "<h2>" + Util.escapeHtml(msg)
                            + "</h2><p><a href='/?code=" + code + "'>返回</a></p>"));
                } else if (path.equals("/remote/key")) {
                    String k = query.getOrDefault("k", "");
                    if (callback != null) callback.onRemoteKey(k);
                    sendText(out, 200, "ok");
                } else if (path.equals("/file")) {
                    String name = query.getOrDefault("name", "");
                    File f = new File(Util.uploadDir(ctx), Util.sanitize(name));
                    if (!f.exists()) f = new File(Util.downloadDir(ctx), Util.sanitize(name));
                    if (f.exists() && f.isFile()) sendFile(out, f);
                    else sendHtml(out, 404, page("未找到", "<h2>文件不存在</h2>"));
                } else if (path.equals("/api/status")) {
                    sendText(out, 200, "{\"ok\":true,\"app\":\"TVFileManager\",\"version\":\"3.0.0\"}");
                } else {
                    sendHtml(out, 200, homePage(code));
                }
                out.flush();
                s.close();
            } catch (Exception e) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }

        String homePage(String code) {
            StringBuilder files = new StringBuilder();
            File[] list = Util.uploadDir(ctx).listFiles();
            if (list != null) {
                for (File f : list) {
                    if (f.isFile()) {
                        try {
                            files.append("<li><a href='/file?name=")
                                    .append(URLEncoder.encode(f.getName(), "UTF-8"))
                                    .append("&code=").append(code).append("'>")
                                    .append(Util.escapeHtml(f.getName())).append("</a> ")
                                    .append(Util.fmtSize(f.length())).append("</li>");
                        } catch (Exception ignored) {}
                    }
                }
            }
            if (files.length() == 0) files.append("<li>暂无已传输文件</li>");
            return page("TV文件管理器 · 快速传输",
                    "<h2>📤 传文件到电视</h2>"
                    + "<form method='post' enctype='multipart/form-data' action='/upload?code=" + code + "'>"
                    + "<input type='file' name='file' multiple style='font-size:18px'><br><br>"
                    + "<button style='font-size:20px;padding:12px 32px'>上传</button></form>"
                    + "<form id='folderForm' method='post' enctype='multipart/form-data' action='/upload?code=" + code + "'>"
                    + "<input type='file' id='folderInput' webkitdirectory directory multiple style='font-size:18px'><br><br>"
                    + "<button style='font-size:20px;padding:12px 32px'>上传整个文件夹</button></form>"
                    + "<script>document.getElementById('folderForm').addEventListener('submit',function(e){"
                    + "var inp=document.getElementById('folderInput');if(!inp.files.length)return;"
                    + "e.preventDefault();var fd=new FormData();"
                    + "for(var i=0;i<inp.files.length;i++){var f=inp.files[i];"
                    + "fd.append('file',f,f.webkitRelativePath||f.name);}"
                    + "fetch(this.action,{method:'POST',body:fd}).then(function(r){return r.text();})"
                    + ".then(function(t){document.body.innerHTML=t;});});</script>"
                    + "<hr><h2>⬇️ 远程下载</h2><p>把 http/https 文件链接提交到电视下载：</p>"
                    + "<form method='post' action='/download-task?code=" + code + "'>"
                    + "<input name='url' placeholder='https://…' style='width:90%;font-size:18px;padding:10px'><br><br>"
                    + "<button style='font-size:20px;padding:12px 32px'>新建下载任务</button></form>"
                    + "<hr><h2>📺 多屏推送文字</h2>"
                    + "<form method='post' action='/push?code=" + code + "'>"
                    + "<input name='text' placeholder='要显示在电视上的文字' style='width:90%;font-size:18px;padding:10px'><br><br>"
                    + "<button style='font-size:20px;padding:12px 32px'>推送</button></form>"
                    + "<hr><h2>🎮 网页遥控器</h2>" + remoteHtml(code)
                    + "<hr><h2>已传输文件</h2><ul>" + files + "</ul>");
        }

        String remoteHtml(String code) {
            String[][] keys = {{"UP", "⬆"}, {"LEFT", "⬅"}, {"OK", "确定"}, {"RIGHT", "➡"},
                    {"DOWN", "⬇"}, {"BACK", "返回"}, {"HOME", "主页"}, {"MENU", "菜单"},
                    {"VOL_UP", "音量+"}, {"VOL_DOWN", "音量-"}, {"MUTE", "静音"}};
            StringBuilder b = new StringBuilder("<div style='display:grid;grid-template-columns:repeat(3,110px);gap:10px'>");
            for (String[] k : keys) {
                b.append("<button onclick=\"fetch('/remote/key?k=").append(k[0])
                        .append("&code=").append(code)
                        .append("')\" style='font-size:20px;padding:18px 0'>").append(k[1]).append("</button>");
            }
            return b.append("</div>").toString();
        }

        String page(String title, String body) {
            return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                    + "<title>" + Util.escapeHtml(title) + "</title>"
                    + "<style>body{font-family:sans-serif;max-width:720px;margin:24px auto;padding:0 16px;"
                    + "background:#101820;color:#eee}a{color:#64b5f6}button{background:#1976d2;color:#fff;border:0;border-radius:8px}"
                    + "input{border-radius:8px;border:1px solid #555;background:#1c2733;color:#eee}hr{border-color:#333}</style>"
                    + "</head><body><h1>📁 TV文件管理器</h1>" + body + "</body></html>";
        }

        File receiveMultipart(BufferedInputStream in, String contentType, long contentLength) throws IOException {
            String boundary = null;
            for (String p : contentType.split(";")) {
                p = p.trim();
                if (p.startsWith("boundary=")) boundary = p.substring(9).replaceAll("^\"|\"$", "");
            }
            if (boundary == null) return null;
            File saved = null;
            // Read part by part. Each part: --boundary CRLF headers CRLF CRLF data CRLF
            String line = readLine(in);
            while (line != null) {
                if (line.equals("--" + boundary + "--")) break;
                if (!line.startsWith("--" + boundary)) { line = readLine(in); continue; }
                String filename = null;
                String h;
                while ((h = readLine(in)) != null && !h.isEmpty()) {
                    String lower = h.toLowerCase(Locale.US);
                    int i = lower.indexOf("filename=");
                    if (i >= 0) {
                        String v = h.substring(i + 9).trim();
                        int semi = v.indexOf(';');
                        if (semi > 0) v = v.substring(0, semi);
                        filename = v.replaceAll("^\"|\"$", "");
                    }
                }
                byte[] delim = ("\r\n--" + boundary).getBytes(StandardCharsets.UTF_8);
                OutputStream fileOut = null;
                File dst = null;
                if (filename != null && !filename.isEmpty()) {
                    String rel = filename.replace('\\', '/');
                    File dir = Util.uploadDir(ctx);
                    int slash = rel.lastIndexOf('/');
                    if (slash > 0) {
                        for (String seg : rel.substring(0, slash).split("/")) {
                            if (!seg.isEmpty() && !seg.equals(".") && !seg.equals(".."))
                                dir = new File(dir, Util.sanitize(seg));
                        }
                        dir.mkdirs();
                    }
                    dst = Util.uniqueFile(dir, Util.sanitize(rel));
                    fileOut = new BufferedOutputStream(new FileOutputStream(dst));
                }
                // Stream until delimiter (KMP-style rolling match)
                int matched = 0;
                int b;
                ByteArrayOutputStream pending = new ByteArrayOutputStream();
                while ((b = in.read()) >= 0) {
                    if (b == (delim[matched] & 0xff)) {
                        pending.write(b);
                        matched++;
                        if (matched == delim.length) break;
                    } else {
                        if (matched > 0) {
                            if (fileOut != null) fileOut.write(pending.toByteArray());
                            pending.reset();
                            matched = 0;
                            // re-check current byte against delimiter start
                            if (b == (delim[0] & 0xff)) { pending.write(b); matched = 1; continue; }
                        }
                        if (fileOut != null) fileOut.write(b);
                    }
                }
                if (fileOut != null) { fileOut.close(); saved = dst; }
                // After delimiter: either "--" (end) or CRLF then next part
                String rest = readLine(in);
                if (rest != null && rest.startsWith("--")) break;
                line = "--" + boundary;
            }
            return saved;
        }

        String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int b, prev = -1;
            while ((b = in.read()) >= 0) {
                if (b == '\n' && prev == '\r') {
                    byte[] data = buf.toByteArray();
                    return new String(data, 0, Math.max(0, data.length - 1), StandardCharsets.UTF_8);
                }
                if (b == '\n') return new String(buf.toByteArray(), StandardCharsets.UTF_8);
                buf.write(b);
                prev = b;
                if (buf.size() > 65536) break;
            }
            if (buf.size() == 0) return null;
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }

        String readBody(InputStream in, long len) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[8192];
            long remain = len;
            while (remain > 0) {
                int n = in.read(tmp, 0, (int) Math.min(tmp.length, remain));
                if (n < 0) break;
                buf.write(tmp, 0, n);
                remain -= n;
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }

        void parseParams(String s, Map<String, String> out) {
            if (s == null) return;
            for (String pair : s.split("&")) {
                int i = pair.indexOf('=');
                try {
                    if (i > 0) out.put(URLDecoder.decode(pair.substring(0, i), "UTF-8"),
                            URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
                    else if (!pair.isEmpty()) out.put(URLDecoder.decode(pair, "UTF-8"), "");
                } catch (Exception ignored) {}
            }
        }

        void sendHtml(OutputStream out, int code, String html) throws IOException {
            byte[] data = html.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                    + "Content-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(data);
        }

        void sendText(OutputStream out, int code, String text) throws IOException {
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + data.length + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(data);
        }

        void sendFile(OutputStream out, File f) throws IOException {
            String head = "HTTP/1.1 200 OK\r\nContent-Type: " + Util.mime(f.getName())
                    + "\r\nContent-Length: " + f.length()
                    + "\r\nContent-Disposition: attachment; filename*=UTF-8''"
                    + URLEncoder.encode(f.getName(), "UTF-8").replace("+", "%20")
                    + "\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                byte[] buf = new byte[128 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
    }

    // ---------------------------------------------------------------- FTP
    static class FtpServer {
        final Context ctx;
        final int port;
        volatile boolean running = false;
        ServerSocket server;
        ExecutorService pool = Executors.newCachedThreadPool();
        volatile int clients = 0;

        FtpServer(Context c, int p) { ctx = c; port = p; }

        void start() throws IOException {
            server = new ServerSocket(port);
            running = true;
            Thread t = new Thread(() -> {
                while (running) {
                    try {
                        Socket s = server.accept();
                        pool.execute(() -> new FtpSession(s).run());
                    } catch (IOException ignored) {}
                }
            }, "ftp-server");
            t.setDaemon(true);
            t.start();
        }

        void stop() {
            running = false;
            try { if (server != null) server.close(); } catch (Exception ignored) {}
            pool.shutdownNow();
        }

        class FtpSession {
            final Socket socket;
            BufferedReader reader;
            OutputStream out;
            String user = "";
            boolean authed = false;
            File cwd;
            ServerSocket passive;
            String renameFrom;

            FtpSession(Socket s) { socket = s; cwd = Util.externalRoot(); }

            File root() { return Util.externalRoot(); }

            File resolve(String arg) throws IOException {
                File f;
                if (arg == null || arg.isEmpty()) f = cwd;
                else if (arg.startsWith("/")) f = new File(root(), arg.substring(1));
                else f = new File(cwd, arg);
                String canon = f.getCanonicalPath();
                String rootCanon = root().getCanonicalPath();
                if (!canon.equals(rootCanon) && !canon.startsWith(rootCanon + "/"))
                    throw new IOException("path outside root");
                return new File(canon);
            }

            String virtual(File f) throws IOException {
                String canon = f.getCanonicalPath();
                String rootCanon = root().getCanonicalPath();
                if (canon.equals(rootCanon)) return "/";
                return canon.substring(rootCanon.length());
            }

            void reply(String s) throws IOException {
                out.write((s + "\r\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            void run() {
                clients++;
                try {
                    socket.setSoTimeout(300000);
                    reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    out = new BufferedOutputStream(socket.getOutputStream());
                    reply("220 TVFileManager FTP ready");
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String cmd, arg = "";
                        int sp = line.indexOf(' ');
                        if (sp > 0) { cmd = line.substring(0, sp).toUpperCase(Locale.US); arg = line.substring(sp + 1).trim(); }
                        else cmd = line.trim().toUpperCase(Locale.US);
                        if (!handle(cmd, arg)) break;
                    }
                } catch (Exception ignored) {
                } finally {
                    clients--;
                    try { socket.close(); } catch (Exception ignored) {}
                    try { if (passive != null) passive.close(); } catch (Exception ignored) {}
                }
            }

            Socket dataSocket() throws IOException {
                if (passive == null) return null;
                passive.setSoTimeout(30000);
                Socket s = passive.accept();
                passive.close();
                passive = null;
                return s;
            }

            boolean handle(String cmd, String arg) throws IOException {
                SharedPreferences p = Util.prefs(ctx);
                switch (cmd) {
                    case "USER":
                        user = arg;
                        if (arg.equalsIgnoreCase("anonymous") && p.getBoolean("ftp_anonymous", false)) {
                            authed = true; reply("230 Anonymous login ok");
                        } else reply("331 Password required");
                        return true;
                    case "PASS": {
                        String expectUser = p.getString("ftp_user", "tv");
                        String expectPass = p.getString("ftp_pass", "tv");
                        if (user.equals(expectUser) && arg.equals(expectPass)) {
                            authed = true; reply("230 Login successful");
                        } else reply("530 Login incorrect");
                        return true;
                    }
                    case "QUIT": reply("221 Bye"); return false;
                    case "SYST": reply("215 UNIX Type: L8"); return true;
                    case "FEAT": reply("211-Features:\r\n UTF8\r\n211 End"); return true;
                    case "OPTS": reply("200 OK"); return true;
                    case "NOOP": reply("200 OK"); return true;
                    case "TYPE": reply("200 Type set"); return true;
                    case "MODE": case "STRU": reply("200 OK"); return true;
                }
                if (!authed) { reply("530 Not logged in"); return true; }
                switch (cmd) {
                    case "PWD": case "XPWD":
                        reply("257 \"" + virtual(cwd) + "\""); return true;
                    case "CWD": {
                        File f = resolve(arg);
                        if (f.isDirectory()) { cwd = f; reply("250 Directory changed"); }
                        else reply("550 Not a directory");
                        return true;
                    }
                    case "CDUP": {
                        File parent = cwd.getParentFile();
                        if (parent != null) {
                            try { cwd = resolve(virtual(parent)); } catch (Exception e) { cwd = root(); }
                        }
                        reply("250 Directory changed"); return true;
                    }
                    case "PASV": {
                        if (passive != null) passive.close();
                        passive = new ServerSocket(0);
                        String ip = Util.localIp(ctx).replace('.', ',');
                        int pp = passive.getLocalPort();
                        reply("227 Entering Passive Mode (" + ip + "," + (pp / 256) + "," + (pp % 256) + ")");
                        return true;
                    }
                    case "EPSV": {
                        if (passive != null) passive.close();
                        passive = new ServerSocket(0);
                        reply("229 Entering Extended Passive Mode (|||" + passive.getLocalPort() + "|)");
                        return true;
                    }
                    case "LIST": case "NLST": {
                        String target = arg.startsWith("-") ? "" : arg;
                        File dir = resolve(target);
                        reply("150 Opening data connection");
                        try (Socket ds = dataSocket();
                             OutputStream dout = new BufferedOutputStream(ds.getOutputStream())) {
                            File[] kids = dir.isDirectory() ? dir.listFiles() : new File[]{dir};
                            if (kids != null) for (File k : kids) {
                                if (cmd.equals("NLST")) {
                                    dout.write((k.getName() + "\r\n").getBytes(StandardCharsets.UTF_8));
                                } else {
                                    String perms = k.isDirectory() ? "drwxr-xr-x" : "-rw-r--r--";
                                    String date = new SimpleDateFormat("MMM dd HH:mm", Locale.US)
                                            .format(new Date(k.lastModified()));
                                    String l = String.format(Locale.US, "%s 1 owner group %d %s %s\r\n",
                                            perms, k.isDirectory() ? 0 : k.length(), date, k.getName());
                                    dout.write(l.getBytes(StandardCharsets.UTF_8));
                                }
                            }
                        }
                        reply("226 Transfer complete");
                        return true;
                    }
                    case "RETR": {
                        File f = resolve(arg);
                        if (!f.isFile()) { reply("550 File not found"); return true; }
                        reply("150 Opening data connection");
                        try (Socket ds = dataSocket();
                             InputStream in = new BufferedInputStream(new FileInputStream(f));
                             OutputStream dout = new BufferedOutputStream(ds.getOutputStream())) {
                            byte[] buf = new byte[128 * 1024];
                            int n;
                            while ((n = in.read(buf)) > 0) dout.write(buf, 0, n);
                        }
                        reply("226 Transfer complete");
                        return true;
                    }
                    case "STOR": {
                        File f = resolve(arg);
                        File parent = f.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        reply("150 Opening data connection");
                        try (Socket ds = dataSocket();
                             InputStream in = new BufferedInputStream(ds.getInputStream());
                             OutputStream fout = new BufferedOutputStream(new FileOutputStream(f))) {
                            byte[] buf = new byte[128 * 1024];
                            int n;
                            while ((n = in.read(buf)) > 0) fout.write(buf, 0, n);
                        }
                        reply("226 Transfer complete");
                        if (callback != null) callback.onUpload(f);
                        return true;
                    }
                    case "DELE": {
                        File f = resolve(arg);
                        reply(f.delete() ? "250 Deleted" : "550 Delete failed");
                        return true;
                    }
                    case "RMD": {
                        File f = resolve(arg);
                        reply(Util.deleteRecursive(f) ? "250 Removed" : "550 Remove failed");
                        return true;
                    }
                    case "MKD": {
                        File f = resolve(arg);
                        reply(f.mkdirs() || f.exists() ? "257 \"" + virtual(f) + "\" created" : "550 Create failed");
                        return true;
                    }
                    case "RNFR":
                        renameFrom = arg; reply("350 Ready for RNTO"); return true;
                    case "RNTO": {
                        if (renameFrom == null) { reply("503 RNFR first"); return true; }
                        File from = resolve(renameFrom), to = resolve(arg);
                        reply(from.renameTo(to) ? "250 Renamed" : "550 Rename failed");
                        renameFrom = null;
                        return true;
                    }
                    case "SIZE": {
                        File f = resolve(arg);
                        if (f.isFile()) reply("213 " + f.length()); else reply("550 Not found");
                        return true;
                    }
                    case "MDTM": {
                        File f = resolve(arg);
                        if (f.exists()) reply("213 " + new SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
                                .format(new Date(f.lastModified())));
                        else reply("550 Not found");
                        return true;
                    }
                    default:
                        reply("502 Command not implemented");
                        return true;
                }
            }
        }
    }
}
