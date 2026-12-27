package tw.pipi.tvfilemanager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/** SMB1/SMB2/SMB3 browsing via jCIFS-NG (LGPL). */
public class Smb {
    public static class Entry {
        public String name, url;
        public boolean directory;
        public long size, modified;
    }

    public static CIFSContext context(String user, String pass) throws Exception {
        Properties p = new Properties();
        p.setProperty("jcifs.smb.client.minVersion", "SMB1");
        p.setProperty("jcifs.smb.client.maxVersion", "SMB311");
        p.setProperty("jcifs.smb.client.dfs.disabled", "true");
        p.setProperty("jcifs.smb.client.signingEnforced", "false");
        p.setProperty("jcifs.smb.client.responseTimeout", "15000");
        p.setProperty("jcifs.smb.client.soTimeout", "30000");
        p.setProperty("jcifs.netbios.wins", "");
        p.setProperty("jcifs.resolveOrder", "DNS");
        CIFSContext base = new BaseContext(new PropertyConfiguration(p));
        if (user == null || user.isEmpty()) {
            return base.withGuestCrendentials();
        }
        String domain = "";
        String u = user;
        int slash = user.indexOf('\\');
        if (slash > 0) { domain = user.substring(0, slash); u = user.substring(slash + 1); }
        return base.withCredentials(new NtlmPasswordAuthenticator(domain, u, pass == null ? "" : pass));
    }

    public static List<Entry> list(String url, String user, String pass) throws Exception {
        if (!url.endsWith("/")) url += "/";
        List<Entry> out = new ArrayList<>();
        try (SmbFile dir = new SmbFile(url, context(user, pass))) {
            SmbFile[] kids = dir.listFiles();
            if (kids != null) {
                for (SmbFile k : kids) {
                    try {
                        Entry e = new Entry();
                        e.name = k.getName().replaceAll("/$", "");
                        e.url = k.getPath();
                        e.directory = k.isDirectory();
                        e.size = e.directory ? 0 : k.length();
                        e.modified = k.lastModified();
                        if (!e.name.isEmpty() && !e.name.equals(".") && !e.name.equals(".."))
                            out.add(e);
                    } catch (Exception ignored) {}
                }
            }
        }
        out.sort((a, b) -> {
            if (a.directory != b.directory) return a.directory ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    public static void download(String url, String user, String pass, File dst, Util.Progress progress) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (SmbFile f = new SmbFile(url, context(user, pass));
             InputStream in = new BufferedInputStream(f.getInputStream());
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            long total = f.length(), done = 0;
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (progress != null && progress.isCancelled()) throw new Exception("已取消");
                out.write(buf, 0, n);
                done += n;
                if (progress != null) progress.onProgress(done, total, dst.getName());
            }
        }
    }
}
