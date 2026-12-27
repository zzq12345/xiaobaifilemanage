package tw.pipi.tvfilemanager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.io.File;

public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        SharedPreferences p = Util.prefs(context);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            if (p.getBoolean("auto_start_servers", false)) {
                try {
                    if (p.getBoolean("http_enabled", false)) Servers.startHttp(context);
                    if (p.getBoolean("ftp_enabled", false)) Servers.startFtp(context);
                    TransferService.start(context, "共享服务已启动");
                } catch (Exception ignored) {}
            }
        } else if (Intent.ACTION_PACKAGE_ADDED.equals(action)) {
            // Auto-delete the APK that was just installed, if the user enabled it.
            if (p.getBoolean("auto_delete_apk", false)) {
                String pending = p.getString("pending_install_apk", "");
                String pkg = intent.getData() != null ? intent.getData().getSchemeSpecificPart() : "";
                String pendingPkg = p.getString("pending_install_pkg", "");
                if (pending != null && !pending.isEmpty() && pkg != null && pkg.equals(pendingPkg)) {
                    try { new File(pending).delete(); } catch (Exception ignored) {}
                    p.edit().remove("pending_install_apk").remove("pending_install_pkg").apply();
                }
            }
        }
    }
}
