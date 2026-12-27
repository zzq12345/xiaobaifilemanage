package tw.pipi.tvfilemanager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

import java.io.File;

/**
 * Receives PackageInstaller session results.
 * Works on Android 9 (API 28) and above: the system sends
 * STATUS_PENDING_USER_ACTION with a confirmation intent, then a final status.
 */
public class InstallReceiver extends BroadcastReceiver {
    public static final String ACTION = "tw.pipi.tvfilemanager.INSTALL_STATUS";

    @Override public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                } catch (Exception e) {
                    Toast.makeText(context, "无法打开系统安装界面：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        SharedPreferences prefs = Util.prefs(context);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, "安装成功", Toast.LENGTH_SHORT).show();
            // Auto-delete the APK after install, if enabled (original setting)
            if (prefs.getBoolean("auto_delete_apk", false)) {
                String path = prefs.getString("pending_install_apk", "");
                if (!path.isEmpty()) {
                    File f = new File(path);
                    if (f.exists()) f.delete();
                }
            }
            prefs.edit().remove("pending_install_apk").remove("pending_install_pkg").apply();
        } else {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            String reason;
            switch (status) {
                case PackageInstaller.STATUS_FAILURE_ABORTED:
                    reason = "已取消安装";
                    break;
                case PackageInstaller.STATUS_FAILURE_BLOCKED:
                    reason = "安装被系统阻止，请允许“安装未知应用”后重试";
                    break;
                case PackageInstaller.STATUS_FAILURE_CONFLICT:
                    reason = "与已安装版本冲突（签名不同或版本更低），请先卸载旧版";
                    break;
                case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                    reason = "此安装包与设备不兼容（系统版本或 CPU 架构）";
                    break;
                case PackageInstaller.STATUS_FAILURE_INVALID:
                    reason = "安装包无效或已损坏";
                    break;
                case PackageInstaller.STATUS_FAILURE_STORAGE:
                    reason = "存储空间不足";
                    break;
                default:
                    reason = "安装失败";
                    break;
            }
            Toast.makeText(context, reason + (message != null ? "\n" + message : ""),
                    Toast.LENGTH_LONG).show();
        }
    }
}
