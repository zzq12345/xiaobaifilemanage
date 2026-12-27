package tw.pipi.tvfilemanager;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;

public class App extends Application {
    public static App instance;

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(
                        TransferService.CHANNEL, "文件传输与下载", NotificationManager.IMPORTANCE_LOW));
            }
        }
        Downloads.get(this).load();
    }
}
