package tw.pipi.tvfilemanager;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

public class TransferService extends Service {
    public static final String CHANNEL = "transfer";
    private static final int NOTIF_ID = 1001;
    private static String lastText = "文件传输服务运行中";

    public static void start(Context c, String text) {
        lastText = text;
        Intent i = new Intent(c, TransferService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, TransferService.class)); } catch (Exception ignored) {}
    }

    public static void maybeStop(Context c) {
        if (!Servers.httpRunning() && !Servers.ftpRunning() && !Downloads.get(c).hasActive()) stop(c);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Notification n = b.setContentTitle("TV文件管理器")
                .setContentText(lastText)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            try { startForeground(NOTIF_ID, n); } catch (Exception ignored) {}
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
