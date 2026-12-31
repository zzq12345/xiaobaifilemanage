package tw.pipi.tvfilemanager;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.wifi.WifiManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public class MainActivity extends Activity implements Servers.Callback, Downloads.Listener {
    static final int BG = 0xFF0A2A66, PANEL = 0xFF38A9FE, ACCENT = 0xFF0B91FF, TEXT = 0xFFFFFFFF, SUB = 0xFF96C8FF;

    SharedPreferences prefs;
    Handler handler = new Handler(Looper.getMainLooper());
    ExecutorService executor = Executors.newCachedThreadPool();

    TextView titleView, pathView, clockView, bottomNameView, bottomSizeView, menuTipView;
    ImageView titleIcon;
    View loadingView, actionBar;
    ListView listView;
    GridView gridView;
    FrameLayout contentFrame, rootFrame, menuDrawer, scanOverlay;
    TextView menuLeftArrow, menuRightArrow;
    LinearLayout bottomBar;
    ItemAdapter adapter, gridAdapter;
    List<Item> items = new ArrayList<>();
    int gridColumns = 6;
    int focusedIndex = 0;
    int pendingSelection = -1;
    View focusedIconView;
    int cleanFocusIndex = 0;
    int cleanDetailFocusIndex = 0;
    boolean downloadsTabCompleted = false;
    List<Item> menuItems = new ArrayList<>();
    int menuPage = 0;
    Runnable scanCancel;
    Runnable mediaMenuAction;
    java.util.Map<String, Integer> homeCounts = new java.util.HashMap<>();
    java.util.Map<String, TextView> homeTipViews = new java.util.HashMap<>();
    int settingsFocusIndex = 0;
    String screen = "home";
    File currentDir;
    Runnable currentRender;
    Deque<Runnable> backStack = new ArrayDeque<>();
    long lastBackTime = 0;

    // file operations
    List<File> clipboard = new ArrayList<>();
    boolean clipboardCut = false;
    boolean selecting = false;
    Set<File> selected = new HashSet<>();
    List<File> currentFiles = new ArrayList<>();
    String pickFolderPurpose = null; // e.g. "download_dir"

    // media
    MediaPlayer audioPlayer;
    Handler mediaHandler = new Handler(Looper.getMainLooper());
    Runnable mediaTicker;
    VideoView videoView;
    boolean mediaActive = false;
    Set<String> knownVolumes = new HashSet<>();

    static class Item {
        String title = "", subtitle = "", icon = "📄";
        Runnable action, longAction;
        File file;
        Uri uri;
        Drawable drawable;
        Boolean checked; // null = no checkbox
        int progress = -1;
        String chip;
        Object tag;
        Item(String t, String s, String i, Runnable a) { title = t; subtitle = s; icon = i; action = a; }
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = Util.prefs(this);
        Servers.callback = this;
        Downloads.get(this).addListener(this);
        buildUi();
        requestRuntimePermissions(); // first launch: auto-request storage/media
        for (File v : Util.volumes(this)) knownVolumes.add(v.getAbsolutePath());
        handleIntent(getIntent());
        if (currentRender == null) replace(this::showHome);
        // No manual settings hunting: runtime permission is requested above;
        // if denied, onRequestPermissionsResult opens the all-files page once.
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (hasAllFilesAccess() && prefs.getBoolean("awaiting_all_files", false)) {
            prefs.edit().remove("awaiting_all_files").apply();
            toast("已获得文件访问权限");
            refresh();
        }
        // Returning from the "install unknown apps" settings page: continue the install
        String pendingPath = prefs.getString("awaiting_install_apk", "");
        if (!pendingPath.isEmpty() && getPackageManager().canRequestPackageInstalls()) {
            prefs.edit().remove("awaiting_install_apk").apply();
            File pendingFile = new File(pendingPath);
            if (pendingFile.exists()) {
                PackageInfo pi = getPackageManager().getPackageArchiveInfo(pendingPath, 0);
                handler.postDelayed(() -> installApk(pendingFile, pi != null ? pi.packageName : null), 400);
            }
        }
        // USB / removable storage quick-open (original: 快速打开)
        if (prefs.getBoolean("usb_quick_open", true)) {
            for (File v : Util.volumes(this)) {
                if (!knownVolumes.contains(v.getAbsolutePath())) {
                    knownVolumes.add(v.getAbsolutePath());
                    new AlertDialog.Builder(this)
                            .setTitle("检测到新的移动设备")
                            .setMessage(v.getAbsolutePath())
                            .setPositiveButton("打开", (d, w) -> go(() -> showDir(v)))
                            .setNegativeButton("取消", null)
                            .show();
                }
            }
        }
    }

    @Override protected void onDestroy() {
        Servers.callback = null;
        Downloads.get(this).removeListener(this);
        stopAudio();
        executor.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------ UI shell (original TV layout)
    float uiScale() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float byW = dm.widthPixels / 1920f;
        float byH = dm.heightPixels / 1080f;
        return Math.max(0.34f, Math.min(byW, byH));
    }
    int sx(int px) { return Math.max(1, Math.round(px * uiScale())); }
    TextView stext(String str, int px, int color) {
        TextView t = new TextView(this);
        t.setText(str);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px * uiScale());
        t.setTextColor(color);
        return t;
    }
    int resId(String name) { return getResources().getIdentifier(name, "drawable", getPackageName()); }
    ImageView iconView(String name, int px) {
        ImageView iv = new ImageView(this);
        int id = resId(name);
        if (id != 0) iv.setImageResource(id);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sx(px), sx(px)));
        return iv;
    }
    GradientDrawable bgGradient() {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0B1E52, 0xFF083D7F, 0xFF0A5CB8, 0xFF0976DD});
        return g;
    }
    StateListDrawable tileBg(int color) {
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(color);
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(color);
        focused.setStroke(Math.max(2, sx(3)), Color.WHITE);
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused}, focused);
        d.addState(new int[]{android.R.attr.state_pressed}, focused);
        d.addState(new int[]{}, normal);
        return d;
    }
    void addHover(final View v) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setOnFocusChangeListener((view, has) -> {
            // Original hover: snapshot scaled by +20px in each dimension, 200ms
            float tx = 1f, ty = 1f;
            if (has && view.getWidth() > 0 && view.getHeight() > 0) {
                tx = (sx(20) + view.getWidth()) / (float) view.getWidth();
                ty = (sx(20) + view.getHeight()) / (float) view.getHeight();
            }
            view.animate().scaleX(tx).scaleY(ty).setDuration(200)
                    .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                    .start();
            if (has) view.bringToFront();
        });
    }

    // Remote focus in grid/list/menu: enlarge the focused item's icon
    // (+20px each dimension, 200ms, same as tile hover), restore the previous.
    void applyItemFocusScale(View itemView) {
        View icon = itemView != null && itemView.getTag() instanceof View
                ? (View) itemView.getTag() : null;
        if (focusedIconView != null && focusedIconView != icon) {
            focusedIconView.animate().scaleX(1f).scaleY(1f).setDuration(200)
                    .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                    .start();
        }
        focusedIconView = icon;
        if (icon == null) return;
        float w = icon.getWidth() > 0 ? icon.getWidth()
                : icon.getLayoutParams() != null ? icon.getLayoutParams().width : 0;
        float h = icon.getHeight() > 0 ? icon.getHeight()
                : icon.getLayoutParams() != null ? icon.getLayoutParams().height : 0;
        if (w <= 0 || h <= 0) return;
        icon.bringToFront();
        icon.animate().scaleX((sx(20) + w) / w).scaleY((sx(20) + h) / h)
                .setDuration(200)
                .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                .start();
    }
    void resetItemFocusScale() {
        if (focusedIconView != null) {
            focusedIconView.animate().cancel();
            focusedIconView.setScaleX(1f);
            focusedIconView.setScaleY(1f);
            focusedIconView = null;
        }
    }
    AbsListView activeListView() {
        if (gridView != null && gridView.getParent() != null) return gridView;
        if (listView != null && listView.getParent() != null) return listView;
        return null;
    }
    // Re-apply icon enlargement to the currently focused item after the
    // adapter rebuilt its views (selection toggle etc.), without moving focus.
    void reapplyItemFocusScale() {
        AbsListView active = activeListView();
        if (active == null) return;
        final int pos = focusedIndex;
        active.post(() -> {
            View child = active.getChildAt(pos - active.getFirstVisiblePosition());
            if (child != null) applyItemFocusScale(child);
        });
    }
    // Refresh check marks in place: no screen rebuild, so remote focus and
    // scroll stay exactly on the file the user just selected/deselected.
    void updateCheckedInPlace() {
        final int pos = focusedIndex;
        for (Item it : items) {
            if (it.file != null) it.checked = selecting ? selected.contains(it.file) : null;
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
        focusedIndex = pos;
        AbsListView active = activeListView();
        if (active != null) {
            active.post(() -> {
                // Menu drawer removal drops focus; without this the remote
                // cannot move at all in multi-select mode.
                if (!active.hasFocus()) active.requestFocus();
                if (active.getSelectedItemPosition() != pos
                        && pos >= 0 && pos < items.size()) {
                    active.setSelection(pos);
                }
                View child = active.getChildAt(pos - active.getFirstVisiblePosition());
                if (child != null) applyItemFocusScale(child);
            });
        }
        updateBottomInfo();
    }
    void toggleSelectedFile(File f) {
        if (selected.contains(f)) selected.remove(f); else selected.add(f);
        updateCheckedInPlace();
    }

    void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackground(bgGradient());

        actionBar = buildActionBar();
        FrameLayout.LayoutParams abLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(120));
        rootFrame.addView(actionBar, abLp);

        contentFrame = new FrameLayout(this);
        contentFrame.setClipChildren(false);
        FrameLayout.LayoutParams cfLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        cfLp.topMargin = sx(120);
        cfLp.bottomMargin = sx(60);
        rootFrame.addView(contentFrame, cfLp);

        listView = new ListView(this);
        listView.setDividerHeight(0);
        listView.setSelector(focusSelector());
        listView.setDrawSelectorOnTop(true);
        listView.setPadding(sx(179), 0, sx(60), 0);
        listView.setClipToPadding(false);
        listView.setClipChildren(false);
        gridView = new GridView(this);
        gridView.setNumColumns(6);
        gridView.setSelector(focusSelector());
        gridView.setDrawSelectorOnTop(true);
        gridView.setPadding(sx(60), 0, sx(60), 0);
        gridView.setClipToPadding(false);
        gridView.setClipChildren(false);
        gridView.setVerticalSpacing(sx(70));
        gridView.setHorizontalSpacing(0);
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        adapter = new ItemAdapter(items, false);
        gridAdapter = new ItemAdapter(items, true);
        listView.setAdapter(adapter);
        gridView.setAdapter(gridAdapter);
        AdapterView.OnItemClickListener click = (p, v, pos, id) -> {
            focusedIndex = pos;
            Item it = items.get(pos);
            if (it.action != null) it.action.run();
        };
        AdapterView.OnItemLongClickListener longClick = (p, v, pos, id) -> {
            focusedIndex = pos;
            Item it = items.get(pos);
            if (it.longAction != null) { it.longAction.run(); return true; }
            return false;
        };
        AdapterView.OnItemSelectedListener selectedListener = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                focusedIndex = pos;
                applyItemFocusScale(v);
                updateBottomInfo();
            }
            @Override public void onNothingSelected(AdapterView<?> p) {
                resetItemFocusScale();
            }
        };
        listView.setOnItemClickListener(click);
        gridView.setOnItemClickListener(click);
        listView.setOnItemLongClickListener(longClick);
        gridView.setOnItemLongClickListener(longClick);
        listView.setOnItemSelectedListener(selectedListener);
        gridView.setOnItemSelectedListener(selectedListener);

        bottomBar = buildBottomInfo();
        FrameLayout.LayoutParams bbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(60), Gravity.BOTTOM);
        rootFrame.addView(bottomBar, bbLp);

        setContentView(rootFrame);
        startClock();
    }

    View buildActionBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.HORIZONTAL);
        titleBox.setGravity(Gravity.CENTER_VERTICAL);
        titleIcon = new ImageView(this);
        titleIcon.setImageResource(resId("logo"));
        titleIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(sx(72), sx(72));
        iconLp.leftMargin = sx(60);
        titleBox.addView(titleIcon, iconLp);
        titleView = stext("小白文件管理器", 40, Color.WHITE);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = sx(24);
        titleBox.addView(titleView, tvLp);
        titleBox.setClickable(true);
        titleBox.setOnClickListener(v -> onBackPressed());
        LinearLayout.LayoutParams titleBoxLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        titleBoxLp.rightMargin = sx(24);
        bar.addView(titleBox, titleBoxLp);

        pathView = stext("", 28, SUB);
        pathView.setSingleLine(true);
        pathView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bar.addView(pathView);

        ProgressBar loading = new ProgressBar(this);
        loadingView = loading;
        loading.setVisibility(View.GONE);
        LinearLayout.LayoutParams loadLp = new LinearLayout.LayoutParams(sx(44), sx(44));
        loadLp.rightMargin = sx(30);
        bar.addView(loading, loadLp);

        WifiView wifi = new WifiView(this);
        LinearLayout.LayoutParams wifiLp = new LinearLayout.LayoutParams(sx(60), sx(60));
        wifiLp.rightMargin = sx(30);
        bar.addView(wifi, wifiLp);

        clockView = stext("", 40, Color.WHITE);
        LinearLayout.LayoutParams clockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clockLp.rightMargin = sx(60);
        bar.addView(clockView, clockLp);
        return bar;
    }

    class WifiView extends View {
        WifiView(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int level = 0;
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null && wm.getConnectionInfo() != null) {
                    level = WifiManager.calculateSignalLevel(wm.getConnectionInfo().getRssi(), 5);
                }
            } catch (Exception ignored) {}
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h * 0.88f;
            paint.setStrokeWidth(Math.max(2f, w * 0.09f));
            for (int i = 0; i < 3; i++) {
                paint.setColor(i < level - 1 ? Color.WHITE : 0x55FFFFFF);
                float r = w * (0.18f + i * 0.16f);
                canvas.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), 225, 90, false, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(level > 0 ? Color.WHITE : 0x55FFFFFF);
            canvas.drawCircle(cx, cy, Math.max(2f, w * 0.07f), paint);
        }
    }

    void startClock() {
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (clockView != null) {
                    clockView.setText(new java.text.SimpleDateFormat("HH:mm", Locale.CHINA)
                            .format(new java.util.Date()));
                }
                handler.postDelayed(this, 15000);
            }
        };
        tick.run();
    }

    LinearLayout buildBottomInfo() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(sx(104), 0, sx(104), 0);
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.HORIZONTAL);
        center.setGravity(Gravity.CENTER);
        bottomNameView = stext("", 30, 0xFFA9D5FF);
        bottomNameView.setSingleLine(true);
        bottomNameView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        bottomSizeView = stext("", 30, 0xFFA9D5FF);
        LinearLayout.LayoutParams sizeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sizeLp.leftMargin = sx(40);
        center.addView(bottomNameView);
        center.addView(bottomSizeView, sizeLp);
        bar.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout menuTip = new LinearLayout(this);
        menuTip.setOrientation(LinearLayout.HORIZONTAL);
        menuTip.setGravity(Gravity.CENTER_VERTICAL);
        View menuIcon = new View(this) {
            @Override protected void onDraw(Canvas canvas) {
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setColor(0xFF78A5FE);
                paint.setStrokeWidth(Math.max(2f, getHeight() * 0.12f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < 3; i++) {
                    float y = getHeight() * (0.25f + i * 0.25f);
                    canvas.drawLine(getWidth() * 0.1f, y, getWidth() * 0.9f, y, paint);
                }
            }
        };
        menuTip.addView(menuIcon, new LinearLayout.LayoutParams(sx(30), sx(30)));
        menuTipView = stext("菜单（新建/删除/修改）", 36, Color.WHITE);
        LinearLayout.LayoutParams menuTipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        menuTipLp.leftMargin = sx(20);
        menuTip.addView(menuTipView, menuTipLp);
        menuTip.setClickable(true);
        menuTip.setFocusable(true);
        menuTip.setPadding(sx(28), sx(10), sx(28), sx(10));
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(0xFF0B91FF);
        menuBg.setCornerRadius(sx(28));
        menuTip.setBackground(menuBg);
        menuTip.setOnClickListener(v -> contextMenu());
        bar.addView(menuTip);
        bar.setVisibility(View.GONE);
        return bar;
    }

    void updateBottomInfo() {
        boolean explorer = screen.startsWith("dir") || screen.startsWith("category")
                || screen.equals("search") || screen.equals("zip");
        bottomBar.setVisibility(explorer ? View.VISIBLE : View.GONE);
        if (!explorer) return;
        if (selecting) {
            bottomNameView.setText("多选模式");
            bottomSizeView.setText("已选 " + selected.size() + " 项");
        } else if (focusedIndex >= 0 && focusedIndex < items.size()) {
            Item it = items.get(focusedIndex);
            bottomNameView.setText(it.title);
            bottomSizeView.setText(it.file != null && it.file.isFile() ? Util.fmtSize(it.file.length()) : "");
        }
    }

    Button headerButton(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32 * uiScale());
        b.setTextColor(Color.WHITE);
        b.setBackground(tileBg(0xFF0B91FF));
        b.setFocusable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, sx(96));
        lp.leftMargin = sx(16);
        b.setLayoutParams(lp);
        return b;
    }

    TextView text(String s, float size, int color, boolean bold) {
        TextView t = stext(s, Math.round(size * 2), color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    StateListDrawable focusSelector() {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.TRANSPARENT);
        focused.setStroke(Math.max(2, sx(3)), Color.WHITE);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.TRANSPARENT);
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused}, focused);
        d.addState(new int[]{android.R.attr.state_selected}, focused);
        d.addState(new int[]{android.R.attr.state_pressed}, focused);
        d.addState(new int[]{}, normal);
        return d;
    }

    java.util.Map<String, Drawable> apkIconCache = new java.util.HashMap<>();
    java.util.Set<String> apkIconLoading = new java.util.HashSet<>();
    java.util.Set<String> apkIconFailed = new java.util.HashSet<>();
    Drawable apkIconDrawable(File f) {
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
        Drawable cached = apkIconCache.get(key);
        if (cached != null) return cached;
        if (!apkIconLoading.contains(key) && !apkIconFailed.contains(key)) {
            apkIconLoading.add(key);
            executor.execute(() -> {
                Drawable icon = null;
                try {
                    android.content.pm.PackageManager pm = getPackageManager();
                    android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
                    if (pi != null && pi.applicationInfo != null) {
                        pi.applicationInfo.sourceDir = f.getAbsolutePath();
                        pi.applicationInfo.publicSourceDir = f.getAbsolutePath();
                        icon = pi.applicationInfo.loadIcon(pm);
                    }
                } catch (Exception ignored) {}
                final Drawable loaded = icon;
                handler.post(() -> {
                    apkIconLoading.remove(key);
                    if (loaded != null) {
                        apkIconCache.put(key, loaded);
                        if (gridView != null) gridView.invalidateViews();
                        if (listView != null) listView.invalidateViews();
                    } else {
                        apkIconFailed.add(key);
                    }
                });
            });
        }
        return fileIconDrawable(f);
    }

    Drawable itemIcon(Item it) {
        if (it.drawable != null) return it.drawable;
        if (it.file != null && Util.isApk(it.file)) return apkIconDrawable(it.file);
        if (it.file != null) return fileIconDrawable(it.file);
        if (it.icon != null && it.icon.startsWith("@")) {
            int id = resId(it.icon.substring(1));
            if (id != 0) return getDrawable(id);
        }
        return null;
    }

    java.util.Map<String, Drawable> iconCache = new java.util.HashMap<>();
    Drawable fileIconDrawable(File f) {
        String key = f.isDirectory() ? "folder" : Util.ext(f.getName());
        if (key.isEmpty()) key = "other";
        Drawable cached = iconCache.get(key);
        if (cached != null) return cached;
        int size = 192;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        String ext = key.toUpperCase(Locale.US);
        if (f.isDirectory()) {
            p.setColor(0xFFE8B93C);
            c.drawRoundRect(new RectF(14, 44, 104, 84), 10, 10, p);
            p.setColor(0xFFF6C94E);
            c.drawRoundRect(new RectF(10, 66, 182, 164), 12, 12, p);
            p.setColor(0xFFD9A62E);
            c.drawRect(10, 66, 182, 82, p);
        } else if (Util.isAudio(f)) {
            p.setColor(0xFF181818);
            c.drawCircle(92, 96, 78, p);
            p.setColor(0xFF333333);
            c.drawCircle(92, 96, 52, p);
            p.setColor(0xFFD92323);
            c.drawCircle(92, 96, 26, p);
            p.setColor(Color.WHITE);
            c.drawCircle(92, 96, 7, p);
            drawExtLabel(c, ext, 0xFF17A8C8);
        } else if (Util.isApk(f)) {
            p.setColor(0xFF29B6F6);
            c.drawRoundRect(new RectF(30, 18, 162, 174), 16, 16, p);
            p.setColor(Color.WHITE);
            c.drawArc(new RectF(58, 34, 134, 96), 180, 180, true, p);
            c.drawRoundRect(new RectF(58, 74, 134, 126), 8, 8, p);
            p.setColor(0xFF29B6F6);
            c.drawCircle(82, 62, 6, p);
            c.drawCircle(110, 62, 6, p);
            p.setColor(Color.WHITE);
            p.setTextSize(30);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("APK", 96, 162, p);
        } else {
            // document
            p.setColor(0xFFF2F2F2);
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(44, 16); path.lineTo(118, 16); path.lineTo(152, 50);
            path.lineTo(152, 176); path.lineTo(44, 176); path.close();
            c.drawPath(path, p);
            p.setColor(0xFFC9C9C9);
            android.graphics.Path fold = new android.graphics.Path();
            fold.moveTo(118, 16); fold.lineTo(118, 50); fold.lineTo(152, 50); fold.close();
            c.drawPath(fold, p);
            if (Util.isVideo(f)) {
                p.setColor(0xFF555555);
                c.drawRoundRect(new RectF(60, 82, 136, 140), 8, 8, p);
                p.setColor(0xFFB45FD6);
                android.graphics.Path tri = new android.graphics.Path();
                tri.moveTo(88, 96); tri.lineTo(88, 126); tri.lineTo(114, 111); tri.close();
                c.drawPath(tri, p);
                drawExtLabel(c, ext, 0xFFB45FD6);
            } else if (Util.isImage(f)) {
                p.setColor(0xFF7EC8F7);
                c.drawRect(60, 88, 136, 146, p);
                p.setColor(0xFF7ED957);
                android.graphics.Path hill = new android.graphics.Path();
                hill.moveTo(60, 146); hill.lineTo(92, 106); hill.lineTo(112, 128);
                hill.lineTo(124, 114); hill.lineTo(136, 146); hill.close();
                c.drawPath(hill, p);
                p.setColor(0xFFFFC94D);
                c.drawCircle(122, 100, 8, p);
                drawExtLabel(c, ext, 0xFFE94F7A);
            } else {
                p.setColor(0xFFBBBBBB);
                for (int i = 0; i < 4; i++) c.drawRect(62, 92 + i * 20, 134, 100 + i * 20, p);
                int color = ext.equals("PDF") ? 0xFFD93A3A : ext.equals("ZIP") || ext.equals("RAR") ? 0xFFE8A13C
                        : ext.equals("DOC") || ext.equals("DOCX") ? 0xFF2B7CD3
                        : ext.equals("XLS") || ext.equals("XLSX") ? 0xFF3FA34D : 0xFF9A9A9A;
                drawExtLabel(c, ext.equals("OTHER") ? "other" : ext, color);
            }
        }
        Drawable d = new BitmapDrawable(getResources(), bmp);
        iconCache.put(key, d);
        return d;
    }
    void drawExtLabel(Canvas c, String ext, int color) {
        if (ext.length() > 5) ext = ext.substring(0, 5);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        float w = 26 + ext.length() * 17;
        c.drawRoundRect(new RectF(192 - w - 8, 30, 184, 64), 8, 8, p);
        p.setColor(Color.WHITE);
        p.setTextSize(24);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(ext, 192 - w / 2 - 8, 55, p);
    }

    class ItemAdapter extends BaseAdapter {
        final List<Item> data;
        final boolean grid;
        ItemAdapter(List<Item> d, boolean g) { data = d; grid = g; }
        @Override public int getCount() { return data.size(); }
        @Override public Object getItem(int i) { return data.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int pos, View convert, ViewGroup parent) {
            Item it = data.get(pos);
            if (grid) return gridCell(it);
            return listRow(it);
        }
        View listRow(Item it) {
            if (screen.equals("downloads")) return downloadRow(it);
            FrameLayout wrap = new FrameLayout(MainActivity.this);
            wrap.setClipChildren(false);
            wrap.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(174)));
            if (Boolean.TRUE.equals(it.checked)) {
                View sel = new View(MainActivity.this);
                sel.setBackgroundColor(0x19FFFFFF);
                FrameLayout.LayoutParams selLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, sx(158));
                selLp.setMargins(sx(6), sx(8), sx(6), 0);
                wrap.addView(sel, selLp);
            }
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setClipChildren(false);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(sx(50), sx(17), sx(50), sx(17));
            Drawable icon = itemIcon(it);
            View iconView;
            if (icon != null) {
                ImageView iv = new ImageView(MainActivity.this);
                iv.setImageDrawable(icon);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconView = iv;
            } else {
                TextView tv = stext(it.icon, 72, Color.WHITE);
                tv.setGravity(Gravity.CENTER);
                iconView = tv;
            }
            wrap.setTag(iconView);
            row.addView(iconView, new LinearLayout.LayoutParams(sx(140), sx(140)));
            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            colLp.leftMargin = sx(60);
            LinearLayout titleRow = new LinearLayout(MainActivity.this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = stext(it.title, 36, Color.WHITE);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
            title.setMarqueeRepeatLimit(-1);
            title.setSelected(true);
            titleRow.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (it.chip != null && !it.chip.isEmpty()) {
                TextView chip = stext(it.chip, 30, Color.WHITE);
                chip.setBackgroundColor(0xFF24ABFF);
                chip.setPadding(sx(8), sx(4), sx(8), sx(4));
                chip.setSingleLine(true);
                chip.setMaxWidth(sx(300));
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                chipLp.leftMargin = sx(28);
                titleRow.addView(chip, chipLp);
            }
            col.addView(titleRow);
            if (it.subtitle != null && !it.subtitle.isEmpty()) {
                // Original file_list_item: size width190 + date, row at marginTop91
                LinearLayout subRow = new LinearLayout(MainActivity.this);
                subRow.setOrientation(LinearLayout.HORIZONTAL);
                String[] parts = it.subtitle.split("        ", 2);
                TextView sub = stext(parts[0], 30, SUB);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                if (parts.length > 1) {
                    subRow.addView(sub, new LinearLayout.LayoutParams(sx(190),
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                    TextView date = stext(parts[1], 30, SUB);
                    date.setSingleLine(true);
                    subRow.addView(date);
                } else {
                    subRow.addView(sub);
                }
                LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                subLp.topMargin = sx(31);
                col.addView(subRow, subLp);
            }
            if (it.progress >= 0) {
                ProgressBar pb = new ProgressBar(MainActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(it.progress);
                LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, sx(18));
                pbLp.topMargin = sx(12);
                col.addView(pb, pbLp);
            }
            row.addView(col, colLp);
            if (it.checked != null) {
                // Original file_select_list_item: 30x30 select mark, marginRight60
                TextView check = stext(it.checked ? "✓" : "○", 30,
                        it.checked ? 0xFF2DD185 : 0xFF96C8FF);
                check.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(sx(30), sx(30));
                checkLp.rightMargin = sx(10);
                row.addView(check, checkLp);
            }
            wrap.addView(row);
            View sep = new View(MainActivity.this);
            sep.setBackgroundColor(0x33FFFFFF);
            FrameLayout.LayoutParams sepLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(1)), Gravity.BOTTOM);
            sepLp.leftMargin = sx(50);
            sepLp.rightMargin = sx(50);
            wrap.addView(sep, sepLp);
            return wrap;
        }
        View downloadRow(Item it) {
            // aria_down_item: height182 padding30, icon120, name36 marginLeft30 top36,
            // sub28 top100, progress320x36 right top40, percent28, status28 right top100
            FrameLayout wrap = new FrameLayout(MainActivity.this);
            wrap.setClipChildren(false);
            wrap.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(182)));
            wrap.setPadding(sx(30), 0, sx(30), 0);
            Drawable icon = itemIcon(it);
            ImageView iv = new ImageView(MainActivity.this);
            if (icon != null) iv.setImageDrawable(icon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(sx(120), sx(120),
                    Gravity.LEFT | Gravity.CENTER_VERTICAL);
            wrap.setTag(iv);
            wrap.addView(iv, ivLp);
            TextView name = stext(it.title, 36, Color.WHITE);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
            name.setMarqueeRepeatLimit(-1);
            name.setSelected(true);
            FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(sx(1058),
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP);
            nameLp.leftMargin = sx(150);
            nameLp.topMargin = sx(36);
            wrap.addView(name, nameLp);
            TextView sub = stext(it.subtitle, 28, SUB);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(sx(1058), sx(36),
                    Gravity.LEFT | Gravity.TOP);
            subLp.leftMargin = sx(150);
            subLp.topMargin = sx(100);
            wrap.addView(sub, subLp);
            if (it.progress >= 0) {
                ProgressBar pb = new ProgressBar(MainActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(it.progress);
                FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(sx(320), sx(36),
                        Gravity.RIGHT | Gravity.TOP);
                pbLp.topMargin = sx(40);
                wrap.addView(pb, pbLp);
                TextView percent = stext(it.progress + "%", 28, Color.WHITE);
                percent.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams pctLp = new FrameLayout.LayoutParams(sx(320), sx(36),
                        Gravity.RIGHT | Gravity.TOP);
                pctLp.topMargin = sx(40);
                wrap.addView(percent, pctLp);
            }
            View sep = new View(MainActivity.this);
            sep.setBackgroundColor(0x33FFFFFF);
            FrameLayout.LayoutParams sepLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(1)), Gravity.BOTTOM);
            wrap.addView(sep, sepLp);
            return wrap;
        }
        View gridCell(Item it) {
            FrameLayout cell = new FrameLayout(MainActivity.this);
            cell.setClipChildren(false);
            int h = screen.equals("apps") ? 270 : screen.equals("lan") ? 244
                    : screen.equals("essential") ? 430 : 230;
            cell.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(h)));
            if (Boolean.TRUE.equals(it.checked)) cell.setBackgroundColor(0x19FFFFFF);
            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setClipChildren(false);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            boolean lan = screen.equals("lan"), apps = screen.equals("apps"),
                    essential = screen.equals("essential");
            col.setPadding(sx(8), sx(lan ? 20 : apps ? 33 : essential ? 80 : 12), sx(8), 0);
            int iconW = lan ? 130 : apps ? 140 : essential ? 130 : 168;
            int iconH = lan ? 138 : apps ? 140 : essential ? 130 : 168;
            Drawable icon = itemIcon(it);
            View iconView;
            if (icon != null) {
                ImageView iv = new ImageView(MainActivity.this);
                iv.setImageDrawable(icon);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconView = iv;
            } else {
                TextView tv = stext(it.icon, 96, Color.WHITE);
                tv.setGravity(Gravity.CENTER);
                iconView = tv;
            }
            cell.setTag(iconView);
            col.addView(iconView, new LinearLayout.LayoutParams(sx(iconW), sx(iconH)));
            TextView name = stext(it.title, lan ? 34 : essential ? 32 : 30, Color.WHITE);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
            name.setMarqueeRepeatLimit(-1);
            name.setSelected(true);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(essential ? 40 : 50));
            // file_grid_item: name height50 at bottom (12+168+50=230); lan name marginTop12
            nameLp.topMargin = sx(lan ? 12 : apps ? 14 : essential ? 180 : 0);
            col.addView(name, nameLp);
            if (it.subtitle != null && !it.subtitle.isEmpty()
                    && (screen.equals("lan") || screen.equals("essential"))) {
                TextView sub = stext(it.subtitle, 26, SUB);
                sub.setGravity(Gravity.CENTER);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(sub);
            }
            if (it.progress >= 0) {
                ProgressBar pb = new ProgressBar(MainActivity.this, null,
                        android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(it.progress);
                col.addView(pb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sx(14)));
            }
            cell.addView(col);
            if (it.checked != null) {
                TextView check = stext(it.checked ? "✓" : "○", 30,
                        it.checked ? 0xFF2DD185 : 0xFF96C8FF);
                FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.RIGHT);
                checkLp.setMargins(0, sx(8), sx(8), 0);
                cell.addView(check, checkLp);
            }
            if (screen.equals("apps")) {
                TextView x = stext("✕", 30, Color.WHITE);
                x.setGravity(Gravity.CENTER);
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(0xFFE94F4F);
                x.setBackground(circle);
                FrameLayout.LayoutParams xLp = new FrameLayout.LayoutParams(sx(40), sx(40),
                        Gravity.TOP | Gravity.RIGHT);
                xLp.setMargins(0, sx(19), sx(24), 0);
                cell.addView(x, xLp);
            }
            return cell;
        }
    }

    void go(Runnable r) {
        if (currentRender != null) backStack.push(currentRender);
        currentRender = r;
        r.run();
    }

    void replace(Runnable r) {
        currentRender = r;
        r.run();
    }

    void refresh() {
        if (currentRender != null && !mediaActive) currentRender.run();
    }

    void detach(View v) {
        if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }
    void setScreen(String scr, String title, String path, List<Item> list, boolean grid) {
        resetItemFocusScale();
        screen = scr;
        mediaActive = false;
        closeMenu();
        titleView.setText(title);
        titleIcon.setVisibility(scr.equals("home") ? View.VISIBLE : View.GONE);
        if (scr.equals("home")) titleIcon.setImageResource(resId("logo"));
        pathView.setText(path == null ? "" : path);
        actionBar.setVisibility(View.VISIBLE);
        items.clear();
        items.addAll(list);
        contentFrame.removeAllViews();
        FrameLayout.LayoutParams cfLp = (FrameLayout.LayoutParams) contentFrame.getLayoutParams();
        cfLp.topMargin = sx(120);
        boolean explorerScr = scr.startsWith("dir") || scr.startsWith("category")
                || scr.equals("search") || scr.equals("zip");
        cfLp.bottomMargin = explorerScr ? sx(60) : 0;
        contentFrame.setLayoutParams(cfLp);
        boolean useGrid = grid && prefs.getString("view_mode", "grid").equals("grid");
        if (scr.equals("apps") || scr.equals("lan") || scr.equals("essential")) useGrid = true;
        gridView.setNumColumns(gridColumns);
        // Original per-screen grid metrics
        if (scr.equals("apps")) { // activity_uninstall: margin60, horiz17, vert40
            gridView.setPadding(sx(60), 0, sx(60), 0);
            gridView.setHorizontalSpacing(sx(17)); gridView.setVerticalSpacing(sx(40));
        } else if (scr.equals("lan")) { // activity_lan: horiz17, vert70, paddingBottom35
            gridView.setPadding(0, 0, 0, sx(35));
            gridView.setHorizontalSpacing(sx(17)); gridView.setVerticalSpacing(sx(70));
        } else { // activity_file_explorer: margin60, vert70
            gridView.setPadding(sx(60), 0, sx(60), 0);
            gridView.setHorizontalSpacing(0); gridView.setVerticalSpacing(sx(70));
        }
        listView.setPadding(sx(179), 0, sx(60), 0);
        if (list.size() == 1 && "@empty_icon".equals(list.get(0).icon)) {
            contentFrame.addView(emptyView(list.get(0)));
            updateBottomInfo();
            return;
        }
        detach(useGrid ? gridView : listView);
        contentFrame.addView(useGrid ? gridView : listView);
        adapter.notifyDataSetChanged();
        gridAdapter.notifyDataSetChanged();
        int sel = pendingSelection >= 0
                ? Math.max(0, Math.min(pendingSelection, Math.max(0, items.size() - 1))) : 0;
        pendingSelection = -1;
        focusedIndex = sel;
        if (useGrid) { gridView.setSelection(sel); gridView.requestFocus(); }
        else { listView.setSelection(sel); listView.requestFocus(); }
        reapplyItemFocusScale();
        updateBottomInfo();
    }

    void setCustomScreen(String scr, String title, String path, View view) {
        resetItemFocusScale();
        screen = scr;
        closeMenu();
        titleView.setText(title);
        titleIcon.setVisibility(scr.equals("home") ? View.VISIBLE : View.GONE);
        if (scr.equals("home")) titleIcon.setImageResource(resId("logo"));
        pathView.setText(path == null ? "" : path);
        actionBar.setVisibility(scr.equals("photo") || scr.equals("video") ? View.GONE : View.VISIBLE);
        contentFrame.removeAllViews();
        contentFrame.addView(view);
        FrameLayout.LayoutParams cfLp = (FrameLayout.LayoutParams) contentFrame.getLayoutParams();
        boolean full = scr.equals("photo") || scr.equals("video");
        cfLp.topMargin = full ? 0 : sx(120);
        cfLp.bottomMargin = 0;
        contentFrame.setLayoutParams(cfLp);
        updateBottomInfo();
    }

    View emptyView(Item it) {
        // layout_explorer_empty: icon 235x214 + bold text42 marginLeft40, centered
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.addView(iconView("empty_icon", 235), new LinearLayout.LayoutParams(sx(235), sx(214)));
        TextView tv = stext(it.title, 42, Color.WHITE);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = sx(40);
        row.addView(tv, tvLp);
        if (it.action != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> it.action.run());
            row.post(row::requestFocus);
        }
        return row;
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    // Original-style dark dialog: 730px wide, logo + title, cancel left / confirm right
    Dialog darkDialog(String title, String message, View extra,
                      String confirmLabel, Runnable ok) {
        Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(sx(30), sx(30), sx(30), sx(30));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0B2E6B, 0xFF0A4A9E});
        bg.setStroke(Math.max(1, sx(2)), 0xFF38A9FE);
        col.setBackground(bg);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, sx(10), 0, 0);
        ImageView logo = iconView("logo", 72);
        head.addView(logo, new LinearLayout.LayoutParams(sx(72), sx(72)));
        TextView tv = stext(title, 40, Color.WHITE);
        tv.setMaxLines(2);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = sx(10);
        head.addView(tv, tvLp);
        col.addView(head);
        if (message != null && !message.isEmpty()) {
            TextView msg = stext(message, 32, 0xFF96C8FF);
            LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            msgLp.topMargin = sx(28);
            col.addView(msg, msgLp);
        }
        if (extra != null) {
            LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            exLp.topMargin = sx(28);
            col.addView(extra, exLp);
        }
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER);
        Button cancel = dialogButton("取消");
        cancel.setOnClickListener(v -> d.dismiss());
        btns.addView(cancel);
        Button confirm = dialogButton(confirmLabel);
        LinearLayout.LayoutParams confLp = new LinearLayout.LayoutParams(sx(306), sx(104));
        confLp.leftMargin = sx(30);
        confirm.setOnClickListener(v -> { d.dismiss(); if (ok != null) ok.run(); });
        btns.addView(confirm, confLp);
        LinearLayout.LayoutParams btnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnsLp.topMargin = sx(36);
        col.addView(btns, btnsLp);
        d.setContentView(col, new ViewGroup.LayoutParams(sx(730),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        d.show();
        // Original confirm dialog focuses the confirm button
        confirm.requestFocus();
        return d;
    }
    Button dialogButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 36 * uiScale());
        b.setTextColor(Color.WHITE);
        b.setBackground(tileBg(0xFF0B91FF));
        b.setFocusable(true);
        b.setLayoutParams(new LinearLayout.LayoutParams(sx(306), sx(104)));
        return b;
    }

    void infoDialog(String title, String message) {
        darkDialog(title, message, null, "确定", null);
    }

    void confirmDialog(String title, String message, Runnable ok) {
        darkDialog(title, message, null, "确定", ok);
    }

    EditText styledEdit(String hint, String initial, boolean password) {
        // edt_style: 612x90, text32 white, hint #A1A1A1, paddingLeft32, selectAllOnFocus
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(initial == null ? "" : initial);
        et.setSingleLine(true);
        et.setSelectAllOnFocus(true);
        et.setGravity(Gravity.CENTER_VERTICAL);
        et.setPadding(sx(32), 0, sx(32), 0);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(0xFFA1A1A1);
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32 * uiScale());
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF0A2A66);
        bg.setStroke(Math.max(1, sx(2)), 0xFF38A9FE);
        et.setBackground(bg);
        if (password) et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setLayoutParams(new LinearLayout.LayoutParams(sx(612), sx(90)));
        return et;
    }

    void inputDialog(String title, String hint, String initial, boolean password,
                     java.util.function.Consumer<String> ok) {
        EditText et = styledEdit(hint, initial, password);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.addView(et);
        Dialog d = darkDialog(title, null, wrap, "确定",
                () -> ok.accept(et.getText().toString().trim()));
        et.requestFocus();
    }

    interface AsyncWork<T> { T run(AtomicBoolean cancelled) throws Exception; }

    void showScanning(String title, Runnable cancel) {
        hideScanning();
        scanCancel = cancel;
        scanOverlay = new FrameLayout(this);
        scanOverlay.setBackground(bgGradient());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        // layout_scanning: marginTop220 from screen top (=100 below action bar),
        // image 450x334, text40 marginTop95
        col.setPadding(0, sx(100), 0, 0);
        ImageView iv = iconView("scanning_icon", 450);
        col.addView(iv, new LinearLayout.LayoutParams(sx(450), sx(334)));
        TextView tv = stext(title, 40, Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.topMargin = sx(95);
        col.addView(tv, tvLp);
        FrameLayout.LayoutParams colLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        scanOverlay.addView(col, colLp);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = sx(120);
        rootFrame.addView(scanOverlay, lp);
        if (loadingView != null) loadingView.setVisibility(View.VISIBLE);
    }
    void hideScanning() {
        if (scanOverlay != null) { rootFrame.removeView(scanOverlay); scanOverlay = null; }
        scanCancel = null;
        if (loadingView != null) loadingView.setVisibility(View.GONE);
    }

    <T> void runAsync(String title, AsyncWork<T> work, java.util.function.Consumer<T> done) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        showScanning(title, () -> cancelled.set(true));
        executor.execute(() -> {
            try {
                T result = work.run(cancelled);
                handler.post(() -> {
                    hideScanning();
                    if (!cancelled.get()) done.accept(result);
                });
            } catch (Exception e) {
                handler.post(() -> {
                    hideScanning();
                    if (!cancelled.get() && !title.equals("正在准备安装")) infoDialog(title + "失败", String.valueOf(e.getMessage()));
                });
            }
        });
    }

    // ------------------------------------------------------------ permissions / intents
    boolean hasAllFilesAccess() {
        // targetSdk 28: legacy external storage. READ/WRITE grant = broad access
        // on Android 9-11+ TV boxes (same approach as other sideloaded file managers).
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) return true;
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true;
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    void requestRuntimePermissions() {
        // targetSdk 28: request legacy storage directly on first launch.
        // (READ_MEDIA_*/POST_NOTIFICATIONS runtime prompts apply to target33+;
        // with target28 notifications are allowed by default on Android 13+.)
        List<String> perms = new ArrayList<>();
        perms.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        List<String> need = new ArrayList<>();
        for (String p : perms) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                                     int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != 1) return;
        if (hasAllFilesAccess()) {
            refresh();
            return;
        }
        // Denied legacy grant: fall back once to the system all-files page
        // (Android 11+ MANAGE_EXTERNAL_STORAGE cannot be granted silently).
        if (Build.VERSION.SDK_INT >= 30 && !prefs.getBoolean("asked_all_files", false)) {
            prefs.edit().putBoolean("asked_all_files", true)
                    .putBoolean("awaiting_all_files", true).apply();
            openAllFilesSettings();
        }
    }

    void promptAllFilesAccess() {
        if (hasAllFilesAccess()) return;
        // Directly request / open the system page, no intermediate dialog.
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestRuntimePermissions();
        } else if (Build.VERSION.SDK_INT >= 30) {
            prefs.edit().putBoolean("awaiting_all_files", true).apply();
            openAllFilesSettings();
        }
    }

    void openAllFilesSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } else {
                requestRuntimePermissions();
            }
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (Exception ignored) { toast("无法打开权限设置"); }
        }
    }

    void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri data = intent.getData();
        if (data == null) return;
        String type = intent.getType();
        if ("http".equals(data.getScheme()) || "https".equals(data.getScheme())) {
            new AlertDialog.Builder(this).setTitle("打开链接").setMessage(data.toString())
                    .setPositiveButton("下载", (d, w) -> { Downloads.get(this).add(data.toString()); replace(this::showDownloads); })
                    .setNeutralButton("播放", (d, w) -> go(() -> showVideo(null, data, data.toString(), null)))
                    .setNegativeButton("取消", null).show();
            replace(this::showHome);
            return;
        }
        String path = data.getPath();
        File f = path != null ? new File(path) : null;
        if (f != null && f.exists()) {
            replace(this::showHome);
            openFile(f, null);
        } else if (type != null && type.startsWith("video")) {
            replace(this::showHome);
            go(() -> showVideo(null, data, "视频", null));
        } else if (type != null && type.startsWith("image")) {
            replace(this::showHome);
            List<Uri> one = new ArrayList<>(); one.add(data);
            go(() -> showPhotoUris(one, 0));
        }
    }

    // ------------------------------------------------------------ home / volumes / browsing
    FrameLayout tile(int color, int w, int h, Runnable action) {
        FrameLayout t = new FrameLayout(this);
        t.setBackground(tileBg(color));
        t.setLayoutParams(new LinearLayout.LayoutParams(sx(w), sx(h)));
        addHover(t);
        t.setOnClickListener(v -> action.run());
        return t;
    }
    void tileContent(FrameLayout t, String icon, int iconPx, String label, String tip, boolean horizontal) {
        if (horizontal) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            // apk/video: icon marginLeft70 top92, label top114; image/music/more: 95/58, label60
            row.setPadding(sx(iconPx >= 144 ? 70 : 95), sx(iconPx >= 144 ? 92 : 58), sx(10), 0);
            row.addView(iconView(icon, iconPx), new LinearLayout.LayoutParams(sx(iconPx), sx(iconPx)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tv = stext(label, 40, Color.WHITE);
            col.addView(tv);
            if (tip != null) {
                TextView tipTv = stext(tip, 24, 0xCCFFFFFF);
                homeTipViews.put(label, tipTv);
                LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tipLp.leftMargin = sx(3);
                tipLp.topMargin = sx(12);
                col.addView(tipTv, tipLp);
            }
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            colLp.leftMargin = sx(30);
            colLp.topMargin = sx(iconPx >= 144 ? 22 : 2);
            row.addView(col, colLp);
            t.addView(row, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            col.addView(iconView(icon, iconPx), new LinearLayout.LayoutParams(sx(iconPx), sx(iconPx)));
            TextView tv = stext(label, 40, Color.WHITE);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.topMargin = sx(18);
            col.addView(tv, tvLp);
            if (tip != null && !tip.isEmpty()) {
                TextView tipTv = stext(tip, 26, 0xCCFFFFFF);
                tipTv.setGravity(Gravity.CENTER);
                col.addView(tipTv);
            }
            t.addView(col, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }
    FrameLayout leftButton(String icon, String label, Runnable action) {
        FrameLayout t = tile(0xFF38A9FE, 316, 126, action);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = iconView(icon, 80);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(sx(80), sx(80));
        ivLp.leftMargin = sx(30);
        row.addView(iv, ivLp);
        TextView tv = stext(label, 32, Color.WHITE);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = sx(26);
        row.addView(tv, tvLp);
        t.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) t.getLayoutParams();
        lp.bottomMargin = sx(8);
        t.setLayoutParams(lp);
        return t;
    }
    String countTip(String key, String unit) {
        Integer n = homeCounts.get(key);
        if (n == null) n = prefs.getInt("count_" + key, -1);
        return n >= 0 ? n + " " + unit : "";
    }
    void refreshHomeCounts() {
        executor.execute(() -> {
            String[][] cats = {{"apk", "个安装包"}, {"video", "个文件夹"}, {"image", "个相册"}, {"music", "首音乐"}};
            for (String[] cat : cats) {
                try {
                    List<File> files = scanCategory(cat[0], new AtomicBoolean(false));
                    homeCounts.put(cat[0], files.size());
                    prefs.edit().putInt("count_" + cat[0], files.size()).apply();
                } catch (Exception ignored) {}
            }
            handler.post(() -> {
                if (!screen.equals("home")) return;
                String[][] labels = {{"apk", "安装", "个安装包"}, {"video", "视频", "个文件夹"},
                        {"image", "图片", "个相册"}, {"music", "音乐", "首音乐"}};
                for (String[] l : labels) {
                    TextView tv = homeTipViews.get(l[1]);
                    Integer n = homeCounts.get(l[0]);
                    if (tv != null && n != null) tv.setText(n + " " + l[2]);
                }
            });
        });
    }

    void showHome() {
        FrameLayout root = new FrameLayout(this);
        LinearLayout board = new LinearLayout(this);
        board.setOrientation(LinearLayout.HORIZONTAL);
        board.setGravity(Gravity.CENTER);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(leftButton("main_clear", "清理", () -> go(this::showClean)));
        left.addView(leftButton("main_uninstall", "卸载", () -> go(() -> showApps(false))));
        left.addView(leftButton("main_lan", "家庭网络", () -> go(this::showLan)));
        left.addView(leftButton("main_wechat", "多屏互动", () -> go(this::showMultiScreen)));
        left.addView(leftButton("main_set", "设置", () -> go(this::showSettings)));
        // Original main_ext: 5 visible, focus wraps last->first / first->last
        for (int i = 0; i < left.getChildCount(); i++) {
            View child = left.getChildAt(i);
            child.setId(View.generateViewId());
        }
        for (int i = 0; i < left.getChildCount(); i++) {
            View child = left.getChildAt(i);
            child.setNextFocusDownId(left.getChildAt((i + 1) % left.getChildCount()).getId());
            child.setNextFocusUpId(left.getChildAt(
                    (i - 1 + left.getChildCount()) % left.getChildCount()).getId());
        }
        board.addView(left);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        FrameLayout apk = tile(0xFF1CCC7C, 416, 328, () -> go(() -> showCategory("apk")));
        tileContent(apk, "main_apk", 144, "安装", countTip("apk", "个安装包"), true);
        mid.addView(apk);
        FrameLayout video = tile(0xFFF74F85, 416, 328, () -> go(() -> showCategory("video")));
        tileContent(video, "main_video", 144, "视频", countTip("video", "个文件夹"), true);
        LinearLayout.LayoutParams videoLp = (LinearLayout.LayoutParams) video.getLayoutParams();
        videoLp.topMargin = sx(8);
        video.setLayoutParams(videoLp);
        mid.addView(video);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        midLp.leftMargin = sx(8);
        board.addView(mid, midLp);

        FrameLayout all = tile(0xFFA763FF, 468, 664, () -> go(() -> showDir(Util.externalRoot())));
        LinearLayout allCol = new LinearLayout(this);
        allCol.setOrientation(LinearLayout.VERTICAL);
        allCol.setPadding(sx(37), sx(37), sx(37), sx(37));
        List<File> vols = Util.volumes(this);
        if (vols.isEmpty()) {
            ImageView iv = iconView("main_all", 144);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(sx(144), sx(144));
            ivLp.gravity = Gravity.CENTER_HORIZONTAL;
            ivLp.topMargin = sx(180);
            allCol.addView(iv, ivLp);
        } else {
            int shown = 0;
            for (File v : vols) {
                if (shown++ >= 4) break;
                String name = v.getAbsolutePath().equals("/storage/emulated/0")
                        || v.equals(Util.externalRoot()) ? "本机存储" : "移动设备 " + v.getName();
                long total = 0, avail = 0;
                try {
                    StatFs sf = new StatFs(v.getAbsolutePath());
                    total = sf.getTotalBytes(); avail = sf.getAvailableBytes();
                } catch (Exception ignored) {}
                LinearLayout volRow = new LinearLayout(this);
                volRow.setOrientation(LinearLayout.HORIZONTAL);
                TextView nameTv = stext(name, 28, 0xFFD6B5FF);
                TextView sizeTv = stext(Util.fmtSize(avail) + "/" + Util.fmtSize(total), 28, 0xFFD6B5FF);
                sizeTv.setGravity(Gravity.RIGHT);
                volRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                volRow.addView(sizeTv);
                allCol.addView(volRow);
                ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setMax(100);
                pb.setProgress(total > 0 ? (int) ((total - avail) * 100 / total) : 0);
                LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, sx(6));
                pbLp.topMargin = sx(14);
                pbLp.bottomMargin = sx(60);
                allCol.addView(pb, pbLp);
            }
        }
        all.addView(allCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView allLabel = stext("全部文件", 40, Color.WHITE);
        allLabel.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams allLabelLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        allLabelLp.bottomMargin = sx(34);
        all.addView(allLabel, allLabelLp);
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(sx(468), sx(664));
        allLp.leftMargin = sx(8);
        board.addView(all, allLp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        FrameLayout image = tile(0xFFFC6742, 400, 216, () -> go(() -> showCategory("image")));
        tileContent(image, "main_image", 100, "图片", countTip("image", "个相册"), true);
        right.addView(image);
        FrameLayout music = tile(0xFFFEB446, 400, 216, () -> go(() -> showCategory("music")));
        tileContent(music, "main_music", 100, "音乐", countTip("music", "首音乐"), true);
        LinearLayout.LayoutParams musicLp = (LinearLayout.LayoutParams) music.getLayoutParams();
        musicLp.topMargin = sx(8);
        music.setLayoutParams(musicLp);
        right.addView(music);
        FrameLayout more = tile(0xFF23C1DD, 400, 216, () -> go(this::showMore));
        tileContent(more, "main_more", 100, "更多", null, true);
        LinearLayout.LayoutParams moreLp = (LinearLayout.LayoutParams) more.getLayoutParams();
        moreLp.topMargin = sx(8);
        more.setLayoutParams(moreLp);
        right.addView(more);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rightLp.leftMargin = sx(8);
        board.addView(right, rightLp);

        image.setId(View.generateViewId());
        more.setNextFocusDownId(image.getId()); // activity_main: more nextFocusDown=image
        FrameLayout.LayoutParams boardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        boardLp.topMargin = sx(110); // marginTop230 from screen top, below 120 action bar
        root.addView(board, boardLp);

        TextView version = stext("v3.3.6", 30, 0xFFA9D5FF);
        FrameLayout.LayoutParams verLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.RIGHT);
        verLp.setMargins(0, 0, sx(60), sx(40));
        root.addView(version, verLp);

        if (!hasAllFilesAccess()) {
            TextView warn = stext("⚠ 未授予所有文件访问权限，点击授权", 30, 0xFFFFC52A);
            warn.setClickable(true);
            warn.setFocusable(true);
            warn.setOnClickListener(v -> promptAllFilesAccess());
            FrameLayout.LayoutParams warnLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.LEFT);
            warnLp.setMargins(sx(60), 0, 0, sx(40));
            root.addView(warn, warnLp);
        }

        setCustomScreen("home", "小白文件管理器", "", root);
        apk.requestFocus();
        refreshHomeCounts();
    }

    class RingView extends View {
        int percent;
        RingView(Context c, int percent) { super(c); this.percent = percent; }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            float stroke = Math.max(2, sx(10));
            p.setStrokeWidth(stroke);
            RectF rect = new RectF(stroke, stroke, getWidth() - stroke, getHeight() - stroke);
            p.setColor(0xFFA3DBFD);
            canvas.drawArc(rect, 0, 360, false, p);
            p.setColor(0xFFFDD028);
            p.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawArc(rect, -90, percent * 3.6f, false, p);
        }
    }

    void showVolumes() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(sx(18), 0, sx(18), sx(82));
        List<File> vols = Util.volumes(this);
        if (vols.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.addView(iconView("empty_icon", 560), new LinearLayout.LayoutParams(sx(560), sx(492)));
            TextView tv = stext("本地无可用磁盘", 40, Color.WHITE);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.topMargin = sx(28);
            empty.addView(tv, tvLp);
            TextView tv2 = stext("请插入U盘或移动硬盘", 40, Color.WHITE);
            tv2.setGravity(Gravity.CENTER);
            empty.addView(tv2, tvLp);
            row.addView(empty);
        }
        for (File v : vols) {
            row.addView(volumeCard(v));
        }
        // Extra entries kept reachable at the end of the row
        row.addView(volumeCardExtra("下载目录", Util.downloadDir(this)));
        row.addView(volumeCardExtra("系统根目录", new File("/")));
        scroll.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setCustomScreen("volumes", "全部文件", "", wrap);
        if (row.getChildCount() > 0) row.getChildAt(0).requestFocus();
    }

    View volumeCard(File v) {
        long total = 0, avail = 0;
        try {
            StatFs sf = new StatFs(v.getAbsolutePath());
            total = sf.getTotalBytes(); avail = sf.getAvailableBytes();
        } catch (Exception ignored) {}
        int usedPct = total > 0 ? (int) ((total - avail) * 100 / total) : 0;
        String name = v.getAbsolutePath().equals("/storage/emulated/0")
                || v.equals(Util.externalRoot()) ? "本机存储" : "移动设备 " + v.getName();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout card = tile(0x3324ABFF, 400, 600, () -> go(() -> showDir(v)));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setGravity(Gravity.CENTER_HORIZONTAL);
        inner.setPadding(0, sx(40), 0, 0);
        FrameLayout ringWrap = new FrameLayout(this);
        RingView ring = new RingView(this, usedPct);
        ringWrap.addView(ring, new FrameLayout.LayoutParams(sx(280), sx(280)));
        ImageView iv = iconView("main_all", 144);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(sx(144), sx(144), Gravity.CENTER);
        ringWrap.addView(iv, ivLp);
        LinearLayout.LayoutParams ringLp = new LinearLayout.LayoutParams(sx(280), sx(280));
        ringLp.bottomMargin = sx(40);
        inner.addView(ringWrap, ringLp);
        // volume_size_style 28 #D2ECFD: 已用： / 总共：
        TextView used = stext("已用：" + Util.fmtSize(total - avail)
                + "\n总共：" + Util.fmtSize(total), 28, 0xFFD2ECFD);
        used.setGravity(Gravity.CENTER);
        inner.addView(used);
        TextView nameTv = stext(name, 40, 0xFFFDFFFF);
        nameTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(95));
        nameTv.setGravity(Gravity.CENTER);
        inner.addView(nameTv, nameLp);
        card.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(card);
        FrameLayout remote = tile(0xFF0B91FF, 432, 118, () -> go(this::showFtp));
        LinearLayout remoteRow = new LinearLayout(this);
        remoteRow.setOrientation(LinearLayout.HORIZONTAL);
        remoteRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView remoteIcon = iconView("main_lan", 36);
        LinearLayout.LayoutParams remoteIconLp = new LinearLayout.LayoutParams(sx(36), sx(36));
        remoteIconLp.leftMargin = sx(108);
        remoteRow.addView(remoteIcon, remoteIconLp);
        TextView remoteTv = stext("共享磁盘", 30, Color.WHITE);
        LinearLayout.LayoutParams remoteTvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        remoteTvLp.leftMargin = sx(24);
        remoteRow.addView(remoteTv, remoteTvLp);
        remote.addView(remoteRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams remoteLp = new LinearLayout.LayoutParams(sx(432), sx(118));
        remoteLp.topMargin = sx(18);
        col.addView(remote, remoteLp);
        card.setId(View.generateViewId());
        remote.setId(View.generateViewId());
        card.setNextFocusDownId(remote.getId()); // volume_item nextFocusDown=remote_btn
        remote.setNextFocusUpId(card.getId());
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.leftMargin = sx(72);
        colLp.rightMargin = sx(72);
        col.setLayoutParams(colLp);
        return col;
    }
    View volumeCardExtra(String name, File dir) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout card = tile(0x3324ABFF, 400, 600, () -> go(() -> showDir(dir)));
        tileContent(card, "main_all", 160, name, dir.getAbsolutePath(), false);
        col.addView(card);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.leftMargin = sx(72);
        colLp.rightMargin = sx(72);
        col.setLayoutParams(colLp);
        return col;
    }

    Comparator<File> fileComparator() {
        String sort = prefs.getString("sort_mode", "name");
        return (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            if (sort.equals("date")) return Long.compare(b.lastModified(), a.lastModified());
            if (sort.equals("date_asc")) return Long.compare(a.lastModified(), b.lastModified());
            if (sort.equals("size")) return Long.compare(b.length(), a.length());
            if (sort.equals("name_desc")) return b.getName().compareToIgnoreCase(a.getName());
            return a.getName().compareToIgnoreCase(b.getName());
        };
    }

    void showDir(File dir) {
        currentDir = dir;
        List<Item> list = new ArrayList<>();
        File[] kids = dir.listFiles();
        List<File> files = new ArrayList<>();
        boolean showHidden = prefs.getBoolean("show_hidden", false);
        if (kids != null) {
            for (File k : kids) {
                if (!showHidden && k.getName().startsWith(".")) continue;
                files.add(k);
            }
        }
        files.sort(fileComparator());
        currentFiles = files;
        if (pickFolderPurpose != null) {
            list.add(new Item("✅ 选择当前文件夹", dir.getAbsolutePath(), "📌", () -> {
                prefs.edit().putString(pickFolderPurpose, dir.getAbsolutePath()).apply();
                pickFolderPurpose = null;
                toast("已设置：" + dir.getAbsolutePath());
                backStack.clear();
                replace(this::showSettings);
            }));
        }
        for (File f : files) list.add(fileItem(f, files));
        if (files.isEmpty()) {
            list.add(new Item("没有内容哦", hasAllFilesAccess() ? "此文件夹为空" : "可能需要授予所有文件访问权限", "@empty_icon",
                    hasAllFilesAccess() ? null : this::promptAllFilesAccess));
        }
        gridColumns = 6;
        boolean isRoot = dir.getAbsolutePath().equals(Util.externalRoot().getAbsolutePath());
        setScreen("dir", isRoot ? "" : (dir.getName().isEmpty() ? dir.getAbsolutePath() : dir.getName()),
                dir.getAbsolutePath(), list, true);
    }

    Item fileItem(File f, List<File> siblings) {
        String sub;
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            sub = (k == null ? 0 : k.length) + " 项        " + Util.fmtDate(f.lastModified());
        } else {
            sub = Util.fmtSize(f.length()) + "        " + Util.fmtDate(f.lastModified());
            if (Util.isApk(f)) {
                PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
                if (pi != null) sub += " · " + pi.packageName + " " + pi.versionName;
            }
        }
        Item it = new Item(f.getName(), sub, Util.iconFor(f), () -> {
            if (selecting) {
                toggleSelectedFile(f);
            } else {
                openFile(f, siblings);
            }
        });
        it.file = f;
        it.checked = selecting ? selected.contains(f) : null;
        if (f.isDirectory() && f.getName().contains(".")) {
            try {
                ApplicationInfo ai = getPackageManager().getApplicationInfo(f.getName(), 0);
                it.chip = String.valueOf(ai.loadLabel(getPackageManager()));
            } catch (Exception ignored) {}
        }
        it.longAction = () -> {
            if (!selecting) {
                selecting = true;
                selected.clear();
                selected.add(f);
                updateCheckedInPlace();
            }
        };
        return it;
    }

    void showCategory(String category) {
        String title = category.equals("apk") ? "安装" : category.equals("image") ? "图片"
                : category.equals("music") ? "音乐" : "视频";
        runAsync("正在扫描" + title, cancelled -> scanCategory(category, cancelled), files -> {
            currentFiles = files;
            List<Item> list = new ArrayList<>();
            if (files.isEmpty()) {
                list.add(new Item("没有内容哦",
                        hasAllFilesAccess() ? "本地暂无此类文件" : "请先授予所有文件访问权限后刷新", "@empty_icon",
                        hasAllFilesAccess() ? null : this::promptAllFilesAccess));
            }
            for (File f : files) {
                Item it = fileItem(f, files);
                it.subtitle = Util.fmtSize(f.length()) + "        " + Util.fmtDate(f.lastModified());
                list.add(it);
            }
            gridColumns = 6;
            setScreen("category_" + category, title, "", list, true);
        });
    }

    List<File> scanCategory(String category, AtomicBoolean cancelled) {
        List<File> out = new ArrayList<>();
        if (category.equals("apk")) {
            scanRecursive(Util.externalRoot(), out, cancelled, 0, new int[]{0},
                    f -> Util.isApk(f));
        } else {
            Uri uri = category.equals("image") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : category.equals("music") ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            String[] cols = {MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED};
            try (Cursor c = getContentResolver().query(uri, cols, null, null,
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (c != null) {
                    int dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
                    int sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
                    while (c.moveToNext() && !cancelled.get()) {
                        String path = dataIdx >= 0 ? c.getString(dataIdx) : null;
                        if (path == null) continue;
                        long size = sizeIdx >= 0 ? c.getLong(sizeIdx) : 0;
                        if (category.equals("image") && prefs.getBoolean("hide_small_image", false) && size < 100 * 1024) continue;
                        File f = new File(path);
                        if (f.exists()) out.add(f);
                    }
                }
            } catch (Exception ignored) {}
            if (out.isEmpty()) {
                // Fallback filesystem scan (e.g. media store not yet indexed)
                scanRecursive(Util.externalRoot(), out, cancelled, 0, new int[]{0}, f ->
                        category.equals("image") ? Util.isImage(f)
                                : category.equals("music") ? Util.isAudio(f) : Util.isVideo(f));
                out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            }
        }
        if (out.size() > 2000) out = new ArrayList<>(out.subList(0, 2000));
        return out;
    }

    interface FileFilter { boolean accept(File f); }

    void scanRecursive(File dir, List<File> out, AtomicBoolean cancelled, int depth, int[] visited, FileFilter filter) {
        if (cancelled.get() || depth > 8 || visited[0] > 80000 || out.size() > 3000) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (cancelled.get()) return;
            visited[0]++;
            String name = k.getName();
            if (k.isDirectory()) {
                if (name.equals("Android") && depth == 0) {
                    // still scan Android/data shallowly for APKs in Download-like folders is rarely useful; skip cache-heavy tree
                    continue;
                }
                if (!name.startsWith(".")) scanRecursive(k, out, cancelled, depth + 1, visited, filter);
            } else if (filter.accept(k)) {
                out.add(k);
            }
        }
    }

    void searchDialog() {
        inputDialog("搜索文件", "输入文件名关键字", "", false, q -> {
            if (q.isEmpty()) return;
            File base = currentDir != null && screen.equals("dir") ? currentDir : Util.externalRoot();
            runAsync("正在搜索", cancelled -> {
                List<File> out = new ArrayList<>();
                scanRecursive(base, out, cancelled, 0, new int[]{0},
                        f -> f.getName().toLowerCase(Locale.US).contains(q.toLowerCase(Locale.US)));
                return out;
            }, files -> {
                currentFiles = files;
                List<Item> list = new ArrayList<>();
                if (files.isEmpty()) list.add(new Item("未找到包含“" + q + "”的文件", base.getAbsolutePath(), "🔍", null));
                for (File f : files) {
                    Item it = fileItem(f, files);
                    it.subtitle = Util.fmtSize(f.length()) + "        " + Util.fmtDate(f.lastModified());
                    list.add(it);
                }
                go(() -> setScreen("search", "搜索：" + q, files.size() + " 个结果", list, false));
            });
        });
    }

    Item menuItem(String icon, String label, Runnable action) {
        return new Item(label, "", "@" + icon, action);
    }
    File focusedFile() {
        if (focusedIndex >= 0 && focusedIndex < items.size()) return items.get(focusedIndex).file;
        return null;
    }
    List<File> menuTargets() {
        if (selecting && !selected.isEmpty()) return new ArrayList<>(selected);
        File f = focusedFile();
        return f != null ? single(f) : new ArrayList<>();
    }

    void contextMenu() {
        if (menuDrawer != null) { closeMenu(); return; }
        if ((screen.equals("photo") || screen.equals("video")) && mediaMenuAction != null) {
            mediaMenuAction.run();
            return;
        }
        List<Item> menu = new ArrayList<>();
        boolean explorer = screen.equals("dir") || screen.startsWith("category")
                || screen.equals("search") || screen.equals("zip");
        if (explorer) {
            List<File> targets = menuTargets();
            boolean inDir = screen.equals("dir") && currentDir != null;
            if (inDir) {
                menu.add(menuItem("menu_new_folder", "新建文件夹", this::newFolderDialog));
                menu.add(menuItem("menu_new_folder", "新建文件", this::newFileDialog));
                menu.add(menuItem("main_all", "文件夹管理（新建/删除/修改）", this::folderManageDialog));
                menu.add(menuItem("air_upload", "上传文件（手机扫码）", () -> {
                    try { if (!Servers.httpRunning()) Servers.startHttp(this); }
                    catch (Exception e) { toast("启动失败：" + e.getMessage()); return; }
                    go(this::showUpload);
                }));
            }
            if (inDir && !selecting && !clipboard.isEmpty()) {
                menu.add(menuItem("menu_paste", "粘贴(" + clipboard.size() + "个)", () -> pasteHere()));
            }
            if (!targets.isEmpty()) {
                menu.add(menuItem("menu_delete", "删除", () ->
                        confirmDialog("删除", "确定删除选中的 " + targets.size() + " 项？", () -> {
                            deleteFiles(targets);
                            selecting = false; selected.clear();
                        })));
                menu.add(menuItem("menu_copy", "复制", () -> {
                    clipboard = new ArrayList<>(targets); clipboardCut = false;
                    selecting = false; selected.clear();
                    toast("已复制，前往目标文件夹按菜单粘贴"); updateCheckedInPlace();
                }));
                menu.add(menuItem("menu_cut", "剪切", () -> {
                    clipboard = new ArrayList<>(targets); clipboardCut = true;
                    selecting = false; selected.clear();
                    toast("已剪切，前往目标文件夹按菜单粘贴"); updateCheckedInPlace();
                }));
            }
            if (!selecting && currentFiles.size() > 1) {
                menu.add(menuItem("menu_select", "多选", () -> {
                    selecting = true; selected.clear();
                    File f = focusedFile(); if (f != null) selected.add(f);
                    updateCheckedInPlace();
                }));
            }
            if (selecting) {
                if (selected.size() == currentFiles.size() && !currentFiles.isEmpty()) {
                    menu.add(menuItem("menu_cancel", "取消全选", () -> {
                        selected.clear(); updateCheckedInPlace();
                    }));
                } else {
                    menu.add(menuItem("menu_select", "全选", () -> {
                        selected.addAll(currentFiles); updateCheckedInPlace();
                    }));
                }
            }
            boolean gridNow = prefs.getString("view_mode", "grid").equals("grid");
            menu.add(menuItem(gridNow ? "menu_list" : "menu_grid", gridNow ? "列表视图" : "网格视图",
                    this::toggleViewMode));
            if (targets.size() == 1) {
                File f = targets.get(0);
                menu.add(menuItem("menu_rename", "重命名", () -> renameDialog(f)));
                menu.add(menuItem("menu_info", "文件属性", () -> showProperties(f)));
            }
            menu.add(menuItem("menu_rescan", "重新扫描", () -> { pendingSelection = focusedIndex; refresh(); }));
            menu.add(menuItem("menu_sort", "排序方式", this::sortDialog));
            if (selecting) {
                menu.add(menuItem("menu_cancel", "退出多选", () -> {
                    selecting = false; selected.clear();
                    updateCheckedInPlace();
                }));
            }
            if (inDir) {
                if (pickFolderPurpose != null) {
                    menu.add(menuItem("menu_select", "选择当前文件夹", () -> {
                        prefs.edit().putString(pickFolderPurpose, currentDir.getAbsolutePath()).apply();
                        pickFolderPurpose = null;
                        toast("已设置：" + currentDir.getAbsolutePath());
                        backStack.clear();
                        replace(this::showSettings);
                    }));
                }
            }
            // Extras after the original menu order (paste/delete/copy/cut/select/
            // view/rename/info/rescan/sort/exit-select/new-folder)
            if (targets.size() == 1 && targets.get(0).isFile()) {
                File f = targets.get(0);
                menu.add(menuItem("menu_open", "打开方式", () -> openWith(f, Util.mime(f.getName()))));
                menu.add(menuItem("menu_share", "分享", () -> shareFile(f)));
                String e = Util.ext(f.getName());
                if (e.equals("zip") || e.equals("jar")) {
                    menu.add(menuItem("menu_paste", "解压", () -> unzipDialog(f)));
                }
            }
            menu.add(menuItem("menu_search", "搜索", this::searchDialog));
        } else if (screen.equals("downloads")) {
            menu.add(menuItem("menu_new_folder", "新建下载", this::addDownloadDialog));
            menu.add(menuItem("menu_delete", "清空任务", () -> {
                Downloads.get(this).clearFinished(); refresh();
            }));
            menu.add(menuItem("main_wechat", Servers.httpRunning() ? "关闭远程提交" : "开启远程提交", this::toggleHttp));
            menu.add(menuItem("menu_info", "使用教程", () -> go(() -> showGuide("download"))));
            menu.add(menuItem("main_all", "下载目录", () -> go(() -> showDir(Util.downloadDir(this)))));
            menu.add(menuItem("menu_rescan", "刷新", this::refresh));
        } else if (screen.equals("lan")) {
            menu.add(menuItem("menu_new_folder", "手动添加", this::addSmbDialog));
            menu.add(menuItem("menu_rescan", "重新扫描", () -> { pendingSelection = focusedIndex; refresh(); }));
            menu.add(menuItem("menu_info", "使用说明", () -> infoDialog("家庭网络",
                    "确保电视与电脑/路由器在同一局域网。\n点击设备浏览共享文件；"
                    + "需要账号时点击“手动添加”输入 IP、用户名与密码。")));
        } else if (screen.equals("ftp")) {
            menu.add(menuItem("main_set", "共享设置", this::ftpSettingsDialog));
            menu.add(menuItem("menu_rescan", "刷新", this::refresh));
        } else if (screen.equals("apps")) {
            menu.add(menuItem("menu_list", "显示全部应用", () -> replace(() -> showApps(true))));
            menu.add(menuItem("menu_rescan", "刷新", this::refresh));
        } else {
            menu.add(menuItem("menu_rescan", "刷新", this::refresh));
            menu.add(menuItem("menu_search", "搜索", this::searchDialog));
            menu.add(menuItem("main_set", "设置", () -> go(this::showSettings)));
            menu.add(menuItem("menu_info", "关于", this::showAbout));
        }
        showMenuDrawer(menu);
    }

    void showMenuDrawer(List<Item> menu) {
        menuItems = menu;
        menuPage = 0;
        menuDrawer = new FrameLayout(this);
        menuDrawer.setBackgroundColor(0xE6000000);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(sx(20), 0, 0, 0);
        TextView title = stext("菜单", 42, Color.WHITE);
        title.setGravity(Gravity.RIGHT);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(80));
        titleLp.topMargin = sx(40);
        titleLp.rightMargin = sx(50);
        col.addView(title, titleLp);
        View divider = new View(this);
        divider.setBackgroundColor(0xFF5B5B5B);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(1)));
        divLp.leftMargin = sx(20); divLp.rightMargin = sx(20);
        col.addView(divider, divLp);
        ListView menuList = new ListView(this);
        menuList.setDividerHeight(sx(16));
        menuList.setSelector(focusSelector());
        menuList.setDrawSelectorOnTop(true);
        menuList.setPadding(sx(80), sx(10), sx(20), sx(10));
        menuList.setClipToPadding(false);
        menuList.setClipChildren(false);
        menuList.setAdapter(new BaseAdapter() {
            @Override public int getCount() {
                int start = menuPage * 7;
                return Math.max(0, Math.min(7, menuItems.size() - start));
            }
            @Override public Object getItem(int i) { return menuItems.get(menuPage * 7 + i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                Item it = menuItems.get(menuPage * 7 + pos);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setClipChildren(false);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(sx(15), 0, sx(15), 0);
                row.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, sx(100)));
                String iconName = it.icon != null && it.icon.startsWith("@") ? it.icon.substring(1) : "menu_info";
                ImageView menuIcon = iconView(iconName, 72);
                row.setTag(menuIcon);
                row.addView(menuIcon, new LinearLayout.LayoutParams(sx(72), sx(72)));
                TextView tv = stext(it.title, 38, Color.WHITE);
                tv.setGravity(Gravity.RIGHT);
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                return row;
            }
        });
        menuList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                applyItemFocusScale(v);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        menuList.setOnItemClickListener((p, v, pos, id) -> {
            Item it = menuItems.get(menuPage * 7 + pos);
            closeMenu();
            if (it.action != null) it.action.run();
        });
        menuDrawer.setTag(menuList);
        col.addView(menuList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        menuDrawer.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (menuItems.size() > 7) {
            // Original popup_menu: arrows 25x38, left margin40, right at edge, center vertical
            menuLeftArrow = stext("‹", 38, Color.WHITE);
            menuLeftArrow.setGravity(Gravity.CENTER);
            menuLeftArrow.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams laLp = new FrameLayout.LayoutParams(
                    sx(25), sx(38), Gravity.LEFT | Gravity.CENTER_VERTICAL);
            laLp.leftMargin = sx(40);
            menuDrawer.addView(menuLeftArrow, laLp);
            menuRightArrow = stext("›", 38, Color.WHITE);
            menuRightArrow.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams raLp = new FrameLayout.LayoutParams(
                    sx(25), sx(38), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            menuDrawer.addView(menuRightArrow, raLp);
        } else {
            menuLeftArrow = null;
            menuRightArrow = null;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sx(550),
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.RIGHT);
        rootFrame.addView(menuDrawer, lp);
        menuDrawer.setTranslationX(sx(550));
        menuDrawer.animate().translationX(0).setDuration(280).start();
        menuList.requestFocus();
        menuList.setSelection(0);
    }

    void menuFlipPage(int dir) {
        int pages = (menuItems.size() + 6) / 7;
        int next = menuPage + dir;
        if (next < 0 || next >= pages || menuDrawer == null) return;
        menuPage = next;
        ListView menuList = (ListView) menuDrawer.getTag();
        menuList.setTranslationX(dir > 0 ? menuList.getWidth() : -menuList.getWidth());
        ((BaseAdapter) menuList.getAdapter()).notifyDataSetChanged();
        menuList.animate().translationX(0).setDuration(dir > 0 ? 280 : 300).start();
        if (menuLeftArrow != null) menuLeftArrow.setVisibility(
                menuPage > 0 ? View.VISIBLE : View.INVISIBLE);
        if (menuRightArrow != null) menuRightArrow.setVisibility(
                menuPage < pages - 1 ? View.VISIBLE : View.INVISIBLE);
        menuList.setSelection(0);
        menuList.requestFocus();
    }

    void closeMenu() {
        if (menuDrawer != null) {
            rootFrame.removeView(menuDrawer);
            menuDrawer = null;
            resetItemFocusScale();
            // Focus was on the menu list; give it back to the file
            // grid/list at the same file, else D-pad does nothing
            // (this broke multi-select entered from the menu).
            AbsListView active = activeListView();
            if (active != null && !items.isEmpty()) {
                int pos = Math.max(0, Math.min(focusedIndex, items.size() - 1));
                focusedIndex = pos;
                active.post(() -> {
                    active.requestFocus();
                    active.setSelection(pos);
                    View child = active.getChildAt(pos - active.getFirstVisiblePosition());
                    if (child != null) applyItemFocusScale(child);
                });
            } else {
                reapplyItemFocusScale();
            }
        }
    }

    void sortDialog() {
        String[] labels = {"名称排序（A→Z）", "名称排序（Z→A）", "时间排序（新→旧）", "时间排序（旧→新）", "大小排序（大→小）"};
        String[] values = {"name", "name_desc", "date", "date_asc", "size"};
        new AlertDialog.Builder(this).setTitle("排序方式").setItems(labels, (d, w) -> {
            prefs.edit().putString("sort_mode", values[w]).apply();
            toast(labels[w]);
            pendingSelection = focusedIndex; refresh();
        }).show();
    }

    void toggleViewMode() {
        String mode = prefs.getString("view_mode", "grid").equals("grid") ? "list" : "grid";
        prefs.edit().putString("view_mode", mode).apply();
        toast(mode.equals("grid") ? "网格视图" : "列表视图");
        pendingSelection = focusedIndex;
        refresh();
    }

    // ------------------------------------------------------------ open / file operations
    void openFile(File f, List<File> siblings) {
        if (f.isDirectory()) { go(() -> showDir(f)); return; }
        if (!f.exists()) { toast("文件不存在"); return; }
        if (Util.isApk(f)) { apkDialog(f); return; }
        if (Util.isImage(f)) {
            List<File> imgs = filterSiblings(siblings, Util::isImage);
            if (imgs.isEmpty()) imgs.add(f);
            int idx = Math.max(0, imgs.indexOf(f));
            go(() -> showPhoto(imgs, idx));
            return;
        }
        if (Util.isVideo(f)) {
            List<File> vids = filterSiblings(siblings, Util::isVideo);
            go(() -> showVideo(f, null, f.getName(), vids));
            return;
        }
        if (Util.isAudio(f)) {
            List<File> auds = filterSiblings(siblings, Util::isAudio);
            if (auds.isEmpty()) auds.add(f);
            go(() -> showAudio(auds, Math.max(0, auds.indexOf(f))));
            return;
        }
        if (Util.isText(f)) { go(() -> showText(f)); return; }
        String e = Util.ext(f.getName());
        if (e.equals("zip") || e.equals("jar")) { zipDialog(f); return; }
        guessTypeDialog(f);
    }

    List<File> filterSiblings(List<File> siblings, FileFilter filter) {
        List<File> out = new ArrayList<>();
        if (siblings != null) for (File s : siblings) if (s.isFile() && filter.accept(s)) out.add(s);
        return out;
    }

    void guessTypeDialog(File f) {
        // dialog_open_file 1360x680 + open_file_guess_label: title32 #96C8FF,
        // guess buttons 200x230 icon120 label24
        Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackgroundColor(0xFF016BE0);
        left.setPadding(sx(50), sx(50), sx(50), sx(50));
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView fileIcon = new ImageView(this);
        fileIcon.setImageDrawable(fileIconDrawable(f));
        fileIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        left.addView(fileIcon, new LinearLayout.LayoutParams(sx(140), sx(140)));
        TextView name = stext(f.getName(), 36, Color.WHITE);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        LinearLayout.LayoutParams nameLp = wrapLp();
        nameLp.topMargin = sx(16);
        left.addView(name, nameLp);
        TextView desc = stext(Util.fmtSize(f.length()), 28, 0xFF96C8FF);
        LinearLayout.LayoutParams descLp = wrapLp();
        descLp.topMargin = sx(40);
        left.addView(desc, descLp);
        root.addView(left, new LinearLayout.LayoutParams(sx(470), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackgroundColor(0xFF0086FE);
        right.setPadding(sx(30), sx(30), sx(30), sx(30));
        TextView title = stext("这个文件无法识别, 他的类型可能是?", 32, 0xFF96C8FF);
        LinearLayout.LayoutParams titleLp = wrapLp();
        titleLp.leftMargin = sx(30);
        titleLp.topMargin = sx(30);
        right.addView(title, titleLp);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[][] types = {{"main_video", "视频"}, {"main_music", "音频"},
                {"main_image", "图像"}, {"menu_info", "文本"}};
        Runnable[] actions = {
                () -> go(() -> showVideo(f, null, f.getName(), null)),
                () -> { List<File> one = new ArrayList<>(); one.add(f); go(() -> showAudio(one, 0)); },
                () -> { List<File> one = new ArrayList<>(); one.add(f); go(() -> showPhoto(one, 0)); },
                () -> go(() -> showText(f))};
        View firstBtn = null;
        for (int i = 0; i < types.length; i++) {
            final int idx = i;
            LinearLayout btn = new LinearLayout(this);
            btn.setOrientation(LinearLayout.VERTICAL);
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(tileBg(Color.TRANSPARENT));
            addHover(btn);
            btn.addView(iconView(types[i][0], 120), new LinearLayout.LayoutParams(sx(120), sx(120)));
            TextView lab = stext(types[i][1], 24, Color.WHITE);
            lab.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams labLp = wrapLp();
            labLp.topMargin = sx(10);
            btn.addView(lab, labLp);
            btn.setOnClickListener(v -> { d.dismiss(); actions[idx].run(); });
            row.addView(btn, new LinearLayout.LayoutParams(sx(200), sx(230)));
            if (firstBtn == null) firstBtn = btn;
        }
        LinearLayout.LayoutParams rowLp = wrapLp();
        rowLp.leftMargin = sx(20);
        rowLp.topMargin = sx(20);
        right.addView(row, rowLp);
        root.addView(right, new LinearLayout.LayoutParams(sx(890), ViewGroup.LayoutParams.MATCH_PARENT));
        d.setContentView(root, new ViewGroup.LayoutParams(sx(1360), sx(680)));
        d.show();
        if (firstBtn != null) firstBtn.requestFocus();
    }

    void openWith(File f, String mime) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(ShareProvider.uriFor(f), mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "打开方式"));
        } catch (ActivityNotFoundException e) {
            toast("没有可打开此文件的应用");
        } catch (Exception e) {
            toast("打开失败：" + e.getMessage());
        }
    }

    void shareFile(File f) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(Util.mime(f.getName()));
            i.putExtra(Intent.EXTRA_STREAM, ShareProvider.uriFor(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "分享"));
        } catch (Exception e) { toast("分享失败：" + e.getMessage()); }
    }

    void apkDialog(File f) {
        PackageManager pm = getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
        StringBuilder msg = new StringBuilder();
        msg.append(f.getName()).append("\n大小：").append(Util.fmtSize(f.length()));
        String pkg = null;
        if (pi != null) {
            pkg = pi.packageName;
            msg.append("\n包名：").append(pi.packageName)
               .append("\n版本：").append(pi.versionName).append(" (").append(pi.versionCode).append(")");
            try {
                PackageInfo installed = pm.getPackageInfo(pi.packageName, 0);
                msg.append("\n已安装版本：").append(installed.versionName)
                   .append(installed.versionCode < pi.versionCode ? "（可升级）"
                           : installed.versionCode > pi.versionCode ? "（此为旧版）" : "（相同版本）");
            } catch (PackageManager.NameNotFoundException e) {
                msg.append("\n状态：未安装");
            }
        } else {
            msg.append("\n无法解析此安装包，可能已损坏");
        }
        final String pkgName = pkg;
        // Already installed: overwrite directly, no prompt dialog
        if (pkgName != null) {
            try {
                pm.getPackageInfo(pkgName, 0);
                installApk(f, pkgName);
                return;
            } catch (PackageManager.NameNotFoundException ignored) {}
        }
        new AlertDialog.Builder(this).setTitle("安装应用").setMessage(msg.toString())
                .setPositiveButton("安装", (d, w) -> installApk(f, pkgName))
                .setNeutralButton("删除安装包", (d, w) -> confirmDialog("删除", "删除 " + f.getName() + "？",
                        () -> { f.delete(); toast("已删除"); refresh(); }))
                .setNegativeButton("取消", null).show();
    }

    void installApk(File f, String pkgName) {
        if (!f.exists() || !f.canRead()) {
            infoDialog("无法安装", "安装包文件不可读：\n" + f.getAbsolutePath()
                    + "\n\n请确认已授予文件访问权限，或把安装包复制到本机存储后再试。");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            prefs.edit().putString("awaiting_install_apk", f.getAbsolutePath()).apply();
            new AlertDialog.Builder(this).setTitle("需要安装权限")
                    .setMessage("Android 9 需要允许本应用“安装未知应用”，才能安装本地 APK。\n"
                            + "授权后返回本应用，将自动继续安装。")
                    .setPositiveButton("去授权", (d, w) -> openUnknownSourcesSettings())
                    .setNegativeButton("取消", (d, w) ->
                            prefs.edit().remove("awaiting_install_apk").apply())
                    .show();
            return;
        }
        if (pkgName != null) {
            prefs.edit().putString("pending_install_apk", f.getAbsolutePath())
                    .putString("pending_install_pkg", pkgName).apply();
        }
        // Primary path: PackageInstaller session (reliable on Android 9 TV boxes,
        // avoids chooser / FileProvider issues with ACTION_VIEW).
        runAsync("正在准备安装", cancelled -> {
            installViaSession(f, pkgName);
            return Boolean.TRUE;
        }, ok -> toast("请在系统界面确认安装"));
    }

    void openUnknownSourcesSettings() {
        // Fallback chain: some Android 9 TV ROMs lack the per-app page
        Intent[] candidates = {
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                new Intent(Settings.ACTION_SECURITY_SETTINGS),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_SETTINGS),
        };
        for (Intent i : candidates) {
            try {
                if (getPackageManager().resolveActivity(i, 0) != null) {
                    startActivity(i);
                    return;
                }
            } catch (Exception ignored) {}
        }
        toast("无法打开设置，请在系统设置中允许安装未知应用");
    }

    void installViaSession(File f, String pkgName) throws Exception {
        PackageInstaller installer = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (pkgName != null) params.setAppPackageName(pkgName);
        // Android 12+: ask system to skip confirmation for updates we own
        if (Build.VERSION.SDK_INT >= 31) {
            try { params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED); }
            catch (Exception ignored) {}
        }
        params.setSize(f.length());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        try {
            try (java.io.OutputStream out = session.openWrite("base.apk", 0, f.length());
                 java.io.InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent statusIntent = new Intent(this, InstallReceiver.class);
            statusIntent.setAction(InstallReceiver.ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, statusIntent, flags);
            session.commit(pending.getIntentSender());
        } catch (Exception e) {
            try { session.abandon(); } catch (Exception ignored) {}
            // Fallback: classic installer intent with content URI
            handler.post(() -> installViaIntent(f));
            throw new Exception("会话安装失败，已尝试系统安装器：" + e.getMessage());
        } finally {
            session.close();
        }
    }

    void installViaIntent(File f) {
        try {
            Intent i = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            i.setDataAndType(ShareProvider.uriFor(f), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            i.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(ShareProvider.uriFor(f), "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                // Avoid resolving back to this app (it also handles APK VIEW intents)
                i.setPackage("com.android.packageinstaller");
                startActivity(i);
            } catch (Exception e2) {
                infoDialog("无法安装", "系统安装器不可用：\n" + e2.getMessage());
            }
        }
    }

    void fileMenu(File f, List<File> siblings) {
        contextMenu();
    }

    List<File> single(File f) { List<File> l = new ArrayList<>(); l.add(f); return l; }

    void updateBottomBar() {
        updateBottomInfo();
    }

    void pasteHere() {
        if (currentDir == null || clipboard.isEmpty()) { toast("剪贴板为空"); return; }
        List<File> sources = new ArrayList<>(clipboard);
        boolean cut = clipboardCut;
        File destDir = currentDir;
        // Check overwrite
        boolean exists = false;
        for (File s : sources) if (new File(destDir, s.getName()).exists()) exists = true;
        Runnable doPaste = () -> {
            ProgressDialog pd = progressDialog(cut ? "正在移动" : "正在粘贴");
            AtomicBoolean cancelled = new AtomicBoolean(false);
            pd.setOnCancelListener(d -> cancelled.set(true));
            pd.show();
            executor.execute(() -> {
                String error = null;
                try {
                    for (File s : sources) {
                        if (cancelled.get()) break;
                        File dst = new File(destDir, s.getName());
                        if (s.getCanonicalPath().equals(dst.getCanonicalPath())) continue;
                        if (cut && s.renameTo(dst)) continue;
                        Util.Progress p = new Util.Progress() {
                            public void onProgress(long done, long total, String name) {
                                handler.post(() -> pd.setMessage(name + " " + (total > 0 ? done * 100 / total + "%" : "")));
                            }
                            public boolean isCancelled() { return cancelled.get(); }
                        };
                        Util.copyRecursive(s, dst, p);
                        if (cut) Util.deleteRecursive(s);
                    }
                } catch (Exception e) { error = e.getMessage(); }
                final String err = error;
                handler.post(() -> {
                    try { pd.dismiss(); } catch (Exception ignored) {}
                    if (err != null) infoDialog("操作失败", err);
                    else toast(cut ? "移动成功" : "粘贴成功");
                    if (cut) clipboard.clear();
                    refresh();
                });
            });
        };
        if (exists) confirmDialog("文件已存在", "目标文件夹已有同名文件，是否覆盖？", doPaste);
        else doPaste.run();
    }

    ProgressDialog progressDialog(String title) {
        ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle(title);
        pd.setMessage("正在处理…");
        pd.setCancelable(true);
        return pd;
    }

    void deleteFiles(List<File> files) {
        runAsync("正在删除", cancelled -> {
            int ok = 0;
            for (File f : files) if (Util.deleteRecursive(f)) ok++;
            return ok;
        }, ok -> { toast("已删除 " + ok + " 项"); pendingSelection = focusedIndex; refresh(); });
    }

    void renameDialog(File f) {
        inputDialog("重命名", "请输入新名称", f.getName(), false, name -> {
            if (name.isEmpty() || name.contains("/")) { toast("名称无效"); return; }
            File dst = new File(f.getParentFile(), name);
            if (dst.exists()) { toast("已存在同名文件"); return; }
            toast(f.renameTo(dst) ? "重命名成功" : "重命名失败");
            refresh();
        });
    }

    void newFolderDialog() {
        File base = currentDir != null ? currentDir : Util.externalRoot();
        inputDialog("新建文件夹", "请输入文件夹名称", "", false, name -> {
            if (name.isEmpty()) { toast("请输入文件夹名称"); return; }
            if (name.contains("/")) { toast("名称无效"); return; }
            File d = new File(base, name);
            toast(d.mkdirs() || d.exists() ? "创建成功" : "创建失败（可能无写入权限）");
            refresh();
        });
    }

    void newFileDialog() {
        File base = currentDir != null ? currentDir : Util.externalRoot();
        inputDialog("新建文件", "请输入文件名称（如 note.txt）", "", false, name -> {
            if (name.isEmpty()) { toast("请输入文件名称"); return; }
            if (name.contains("/")) { toast("名称无效"); return; }
            File f = new File(base, name);
            if (f.exists()) { toast("已存在同名文件"); return; }
            try {
                toast(f.createNewFile() ? "创建成功" : "创建失败（可能无写入权限）");
            } catch (Exception e) {
                toast("创建失败：" + e.getMessage());
            }
            refresh();
        });
    }

    void folderManageDialog() {
        File dir = currentDir != null ? currentDir : Util.externalRoot();
        boolean isRoot = dir.getAbsolutePath().equals(Util.externalRoot().getAbsolutePath())
                || dir.getParentFile() == null;
        String[] items = {"新建文件夹", "新建文件", "修改当前文件夹名称", "删除当前文件夹"};
        new AlertDialog.Builder(this)
                .setTitle("文件夹管理：" + (isRoot ? "本机存储" : dir.getName()))
                .setItems(items, (d, w) -> {
                    if (w == 0) newFolderDialog();
                    else if (w == 1) newFileDialog();
                    else if (isRoot) toast("本机存储根目录不能修改或删除");
                    else if (w == 2) {
                        inputDialog("修改文件夹名称", "请输入新名称", dir.getName(), false, name -> {
                            if (name.isEmpty() || name.contains("/")) { toast("名称无效"); return; }
                            File dst = new File(dir.getParentFile(), name);
                            if (dst.exists()) { toast("已存在同名文件夹"); return; }
                            if (dir.renameTo(dst)) { toast("修改成功"); replace(() -> showDir(dst)); }
                            else toast("修改失败");
                        });
                    } else {
                        confirmDialog("删除文件夹", "确定删除当前文件夹「" + dir.getName() + "」及里面全部内容？", () -> {
                            File parent = dir.getParentFile();
                            runAsync("正在删除", cancelled -> Util.deleteRecursive(dir) ? 1 : 0, ok -> {
                                toast(ok > 0 ? "已删除" : "删除失败");
                                if (ok > 0 && parent != null) replace(() -> showDir(parent));
                                else refresh();
                            });
                        });
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showProperties(File f) {
        runAsync("正在计算", cancelled -> f.isDirectory() ? Util.dirSize(f) : f.length(), size -> {
            // file_info_dialog: 730 wide, title40 in 90, divider2 margins60,
            // labels28 #A8A8A8 / values28 #EBEBEB, rows marginBottom20, btn 306x104
            Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFF0B2E6B, 0xFF0A4A9E});
            bg.setStroke(Math.max(1, sx(2)), 0xFF38A9FE);
            col.setBackground(bg);
            FrameLayout titleWrap = new FrameLayout(this);
            TextView title = stext(f.getName(), 40, Color.WHITE);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            titleLp.leftMargin = sx(125); titleLp.rightMargin = sx(125);
            titleWrap.addView(title, titleLp);
            col.addView(titleWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(90)));
            View div = new View(this);
            div.setBackgroundColor(0xFF242424);
            LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(2)));
            divLp.leftMargin = sx(60); divLp.rightMargin = sx(60);
            col.addView(div, divLp);
            LinearLayout rows = new LinearLayout(this);
            rows.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            LinearLayout values = new LinearLayout(this);
            values.setOrientation(LinearLayout.VERTICAL);
            String[][] data = {
                    {"文件大小:", Util.fmtSize(size)},
                    {"修改时间:", Util.fmtDate(f.lastModified())},
                    {"文件位置:", f.getAbsolutePath()}};
            for (int i = 0; i < data.length; i++) {
                TextView lab = stext(data[i][0], 28, 0xFFA8A8A8);
                lab.setMaxWidth(sx(300));
                TextView val = stext(data[i][1], 28, 0xFFEBEBEB);
                if (i == 2) val.setMaxLines(6);
                LinearLayout.LayoutParams labLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i < 2) { labLp.bottomMargin = sx(20); valLp.bottomMargin = sx(20); }
                labels.addView(lab, labLp);
                values.addView(val, valLp);
            }
            rows.addView(labels);
            LinearLayout.LayoutParams valuesLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            valuesLp.leftMargin = sx(24);
            rows.addView(values, valuesLp);
            LinearLayout.LayoutParams rowsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowsLp.setMargins(sx(60), sx(36), sx(60), 0);
            col.addView(rows, rowsLp);
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.setGravity(Gravity.CENTER);
            Button copy = dialogButton("复制路径");
            copy.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", f.getAbsolutePath()));
                toast("路径已复制");
                d.dismiss();
            });
            btns.addView(copy);
            Button confirm = dialogButton("确定");
            LinearLayout.LayoutParams confLp = new LinearLayout.LayoutParams(sx(306), sx(104));
            confLp.leftMargin = sx(30);
            confirm.setOnClickListener(v -> d.dismiss());
            btns.addView(confirm, confLp);
            LinearLayout.LayoutParams btnsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            btnsLp.topMargin = sx(50);
            btnsLp.bottomMargin = sx(25);
            col.addView(btns, btnsLp);
            d.setContentView(col, new ViewGroup.LayoutParams(sx(730),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            d.show();
            confirm.requestFocus();
        });
    }

    void zipDialog(File f) {
        String[] options = {"解压到同名文件夹", "浏览压缩包内容", "用其他应用打开"};
        new AlertDialog.Builder(this).setTitle(f.getName()).setItems(options, (d, w) -> {
            if (w == 0) unzipDialog(f);
            else if (w == 1) browseZip(f);
            else openWith(f, "application/zip");
        }).show();
    }

    void unzipDialog(File f) {
        String base = f.getName().replaceAll("\\.[^.]+$", "");
        File dest = new File(f.getParentFile(), base);
        confirmDialog("解压文件", "解压到：\n" + dest.getAbsolutePath(), () -> {
            runAsync("正在解压", cancelled -> {
                unzip(f, dest, cancelled);
                return dest;
            }, d -> {
                new AlertDialog.Builder(this).setTitle("解压成功").setMessage(d.getAbsolutePath())
                        .setPositiveButton("进入文件夹", (dlg, w) -> go(() -> showDir(d)))
                        .setNegativeButton("取消", null).show();
            });
        });
    }

    void unzip(File zip, File dest, AtomicBoolean cancelled) throws Exception {
        if (!dest.exists()) dest.mkdirs();
        String destCanon = dest.getCanonicalPath();
        try (ZipInputStream zis = new ZipInputStream(new java.io.BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry entry;
            byte[] buf = new byte[64 * 1024];
            while ((entry = zis.getNextEntry()) != null) {
                if (cancelled.get()) throw new Exception("已取消");
                File out = new File(dest, entry.getName());
                if (!out.getCanonicalPath().startsWith(destCanon + "/")) continue; // zip-slip guard
                if (entry.isDirectory()) { out.mkdirs(); continue; }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                }
            }
        }
    }

    void browseZip(File f) {
        runAsync("正在读取压缩包", cancelled -> {
            List<String> names = new ArrayList<>();
            try (ZipFile zf = new ZipFile(f)) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    names.add((e.isDirectory() ? "📁 " : "📄 ") + e.getName()
                            + (e.isDirectory() ? "" : " · " + Util.fmtSize(e.getSize())));
                    if (names.size() > 2000) break;
                }
            }
            return names;
        }, names -> {
            List<Item> list = new ArrayList<>();
            list.add(new Item("解压全部", f.getName(), "🗜", () -> unzipDialog(f)));
            for (String n : names) list.add(new Item(n, "", "", null));
            go(() -> setScreen("zip", f.getName(), names.size() + " 项", list, false));
        });
    }

    // ------------------------------------------------------------ media viewers

    LinearLayout bottomIconBar(String[][] defs, Runnable[] actions) {
        // activity_photo_view tool_bar: height400 paddingBottom30, buttons 150x180
        // margins70, icon72 marginTop30, label30 #999999 at marginTop126
        return bottomIconBar(defs, actions, 150, 180, 70, 24);
    }

    LinearLayout bottomIconBar(String[][] defs, Runnable[] actions,
                               int btnW, int btnH, int margin, int labelGap) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0xE6000000});
        bar.setBackground(g);
        bar.setPadding(0, 0, 0, sx(30));
        for (int i = 0; i < defs.length; i++) {
            final int idx = i;
            LinearLayout btn = new LinearLayout(this);
            btn.setOrientation(LinearLayout.VERTICAL);
            btn.setGravity(Gravity.CENTER_HORIZONTAL);
            btn.setBackground(tileBg(Color.TRANSPARENT));
            addHover(btn);
            ImageView icon = iconView(defs[i][0], 72);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(sx(72), sx(72));
            iconLp.topMargin = sx(btnH == 220 ? 44 : 30);
            btn.addView(icon, iconLp);
            TextView tv = stext(defs[i][1], 30, 0xFF999999);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tvLp.topMargin = sx(labelGap);
            btn.addView(tv, tvLp);
            btn.setOnClickListener(v -> actions[idx].run());
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(sx(btnW), sx(btnH));
            btnLp.leftMargin = sx(margin);
            btnLp.rightMargin = sx(margin);
            bar.addView(btn, btnLp);
        }
        return bar;
    }

    void showBottomMenu(String[][] defs, Runnable[] actions) {
        // layout_down_menu: 1920x400, buttons 180x220 margins50, icon72, label marginTop30
        closeMenu();
        menuDrawer = new FrameLayout(this);
        LinearLayout bar = bottomIconBar(defs, actions, 180, 220, 50, 30);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(400), Gravity.BOTTOM);
        menuDrawer.addView(bar, barLp);
        rootFrame.addView(menuDrawer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (bar.getChildCount() > 0) bar.getChildAt(0).requestFocus();
    }

    void stopMedia() {
        stopAudio();
        if (videoView != null) {
            try { videoView.stopPlayback(); } catch (Exception ignored) {}
            videoView = null;
        }
        if (mediaTicker != null) mediaHandler.removeCallbacks(mediaTicker);
        mediaActive = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void showPhoto(List<File> files, int index) {
        List<Uri> uris = new ArrayList<>();
        for (File f : files) uris.add(Uri.fromFile(f));
        showPhotoInternal(files, uris, index);
    }

    void showPhotoUris(List<Uri> uris, int index) {
        showPhotoInternal(null, uris, index);
    }

    void showPhotoInternal(List<File> files, List<Uri> uris, int startIndex) {
        mediaActive = true;
        final int[] idx = {Math.max(0, Math.min(startIndex, uris.size() - 1))};
        final float[] rotation = {0};
        final boolean[] slideshow = {false};
        final boolean[] actualSize = {false};

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView indexTv = stext("", 30, Color.WHITE);
        indexTv.setPadding(sx(24), sx(8), sx(24), sx(8));
        GradientDrawable oval = new GradientDrawable();
        oval.setColor(0x66000000);
        oval.setCornerRadius(sx(30));
        indexTv.setBackground(oval);
        FrameLayout.LayoutParams indexLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.RIGHT);
        indexLp.setMargins(0, sx(34), sx(34), 0);
        root.addView(indexTv, indexLp);
        TextView leftArrow = stext("‹", 56, 0xAAFFFFFF);
        leftArrow.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(
                sx(56), sx(56), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        leftLp.leftMargin = sx(10);
        root.addView(leftArrow, leftLp);
        TextView rightArrow = stext("›", 56, 0xAAFFFFFF);
        rightArrow.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(
                sx(56), sx(56), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        rightLp.rightMargin = sx(10);
        root.addView(rightArrow, rightLp);

        Runnable load = () -> {
            rotation[0] = 0;
            iv.setRotation(0);
            indexTv.setText((idx[0] + 1) + "/" + uris.size());
            try {
                if (files != null) {
                    iv.setImageBitmap(decodeSampled(files.get(idx[0]), 1920, 1080));
                } else {
                    iv.setImageURI(uris.get(idx[0]));
                }
            } catch (Exception e) {
                toast("图片加载失败");
            }
        };
        Runnable next = () -> { idx[0] = (idx[0] + 1) % uris.size(); load.run(); };
        Runnable prev = () -> { idx[0] = (idx[0] - 1 + uris.size()) % uris.size(); load.run(); };
        leftArrow.setClickable(true);
        leftArrow.setOnClickListener(v -> prev.run());
        rightArrow.setClickable(true);
        rightArrow.setOnClickListener(v -> next.run());
        iv.setClickable(true);
        iv.setOnClickListener(v -> next.run());

        final LinearLayout[] toolbar = {null};
        Runnable toggleToolbar = () -> {
            if (toolbar[0].getVisibility() == View.VISIBLE) {
                toolbar[0].setVisibility(View.GONE);
                iv.requestFocus();
            } else {
                toolbar[0].setVisibility(View.VISIBLE);
                if (toolbar[0].getChildCount() > 0) toolbar[0].getChildAt(0).requestFocus();
            }
        };
        mediaMenuAction = toggleToolbar;
        String[][] defs = {{"menu_rescan", "向左旋转"}, {"menu_rescan", "向右旋转"},
                {"menu_open", "幻灯片"}, {"menu_grid", "全屏"}, {"menu_search", "实际大小"},
                {"menu_info", "详情"}, {"menu_delete", "删除"}};
        Runnable[] actions = {
                () -> { rotation[0] -= 90; iv.setRotation(rotation[0]); },
                () -> { rotation[0] += 90; iv.setRotation(rotation[0]); },
                () -> {
                    slideshow[0] = !slideshow[0];
                    toast(slideshow[0] ? "幻灯片播放" : "停止幻灯片");
                    if (slideshow[0]) {
                        mediaTicker = new Runnable() {
                            @Override public void run() {
                                if (!slideshow[0] || !mediaActive) return;
                                if (idx[0] >= uris.size() - 1) {
                                    slideshow[0] = false;
                                    toast("幻灯片播放结束");
                                    return;
                                }
                                next.run();
                                mediaHandler.postDelayed(this, 3000);
                            }
                        };
                        mediaHandler.postDelayed(mediaTicker, 3000);
                    }
                },
                () -> { actualSize[0] = false; iv.setScaleType(ImageView.ScaleType.FIT_CENTER); },
                () -> {
                    actualSize[0] = !actualSize[0];
                    iv.setScaleType(actualSize[0] ? ImageView.ScaleType.CENTER : ImageView.ScaleType.FIT_CENTER);
                },
                () -> { if (files != null) showProperties(files.get(idx[0])); },
                () -> {
                    if (files == null) return;
                    confirmDialog("删除", "删除这张图片？", () -> {
                        files.get(idx[0]).delete();
                        files.remove(idx[0]);
                        uris.remove(idx[0]);
                        if (uris.isEmpty()) { onBackPressed(); return; }
                        idx[0] = Math.min(idx[0], uris.size() - 1);
                        load.run();
                    });
                }};
        toolbar[0] = bottomIconBar(defs, actions);
        toolbar[0].setVisibility(View.GONE);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(400), Gravity.BOTTOM);
        root.addView(toolbar[0], barLp);

        load.run();
        setCustomScreen("photo", "图片查看", "", root);
        mediaActive = true;
        iv.setFocusable(true);
        iv.requestFocus();
        iv.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { next.run(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { prev.run(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_MENU) { toggleToolbar.run(); return true; }
            return false;
        });
    }

    Bitmap decodeSampled(File f, int reqW, int reqH) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        int scale = 1;
        while (opts.outWidth / scale > reqW * 2 || opts.outHeight / scale > reqH * 2) scale *= 2;
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = scale;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
    }

    static class Subtitle {
        long start, end;
        String text;
    }

    List<Subtitle> parseSrt(File f) {
        List<Subtitle> out = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            Subtitle cur = null;
            StringBuilder sb = new StringBuilder();
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.contains("-->")) {
                    String[] parts = line.split("-->");
                    cur = new Subtitle();
                    cur.start = parseSrtTime(parts[0].trim());
                    cur.end = parseSrtTime(parts[1].trim());
                    sb.setLength(0);
                } else if (line.isEmpty()) {
                    if (cur != null) { cur.text = sb.toString().trim(); out.add(cur); cur = null; }
                } else if (cur != null && !line.matches("\\d+")) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(line.replaceAll("<[^>]+>", ""));
                }
            }
            if (cur != null) { cur.text = sb.toString().trim(); out.add(cur); }
        } catch (Exception ignored) {}
        return out;
    }

    long parseSrtTime(String s) {
        try {
            s = s.replace(',', '.');
            String[] p = s.split(":");
            long h = Long.parseLong(p[0]), m = Long.parseLong(p[1]);
            double sec = Double.parseDouble(p[2]);
            return (h * 3600 + m * 60) * 1000 + (long) (sec * 1000);
        } catch (Exception e) { return 0; }
    }

    void showVideo(File file, Uri uri, String title, List<File> siblings) {
        stopAudio();
        mediaActive = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        videoView = new VideoView(this);
        root.addView(videoView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView subtitleView = stext("", 44, Color.WHITE);
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setShadowLayer(4, 2, 2, Color.BLACK);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        subLp.bottomMargin = sx(330);
        root.addView(subtitleView, subLp);

        // Top title gradient (original video player)
        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setPadding(sx(30), sx(15), sx(40), 0);
        titleBar.setGravity(Gravity.TOP);
        GradientDrawable topGrad = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE6000000, 0x00000000});
        titleBar.setBackground(topGrad);
        TextView videoName = stext(title, 36, 0xFF999999);
        videoName.setSingleLine(true);
        videoName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBar.addView(videoName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView videoClock = stext(new java.text.SimpleDateFormat("HH:mm", Locale.CHINA)
                .format(new java.util.Date()), 36, 0xFF999999);
        titleBar.addView(videoClock);
        root.addView(titleBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(200), Gravity.TOP));

        // Bottom controller gradient
        LinearLayout controller = new LinearLayout(this);
        controller.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable botGrad = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0xE6000000});
        controller.setBackground(botGrad);
        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        transport.setGravity(Gravity.CENTER_VERTICAL);
        transport.setPadding(sx(606), 0, 0, 0);
        TextView prevBtn = stext("⏮", 50, Color.WHITE);
        prevBtn.setGravity(Gravity.CENTER);
        prevBtn.setBackground(tileBg(Color.TRANSPARENT));
        addHover(prevBtn);
        TextView playBtn = stext("⏸", 50, Color.WHITE);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setBackground(tileBg(Color.TRANSPARENT));
        addHover(playBtn);
        TextView nextBtn = stext("⏭", 50, Color.WHITE);
        nextBtn.setGravity(Gravity.CENTER);
        nextBtn.setBackground(tileBg(Color.TRANSPARENT));
        addHover(nextBtn);
        transport.addView(prevBtn, new LinearLayout.LayoutParams(sx(236), sx(150)));
        transport.addView(playBtn, new LinearLayout.LayoutParams(sx(236), sx(150)));
        transport.addView(nextBtn, new LinearLayout.LayoutParams(sx(236), sx(150)));
        controller.addView(transport, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(150)));
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView timeCurrent = stext("00:00:00", 32, Color.WHITE);
        timeCurrent.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        SeekBar seekBar = new SeekBar(this);
        seekBar.setFocusable(false);
        TextView timeTotal = stext("00:00:00", 32, Color.WHITE);
        seekBar.setPadding(sx(10), sx(30), sx(10), sx(30));
        seekRow.addView(timeCurrent, new LinearLayout.LayoutParams(sx(170), sx(80)));
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(sx(1550), sx(80));
        seekLp.leftMargin = sx(10);
        seekRow.addView(seekBar, seekLp);
        LinearLayout.LayoutParams totalLp = new LinearLayout.LayoutParams(sx(170), sx(80));
        totalLp.leftMargin = sx(10);
        seekRow.addView(timeTotal, totalLp);
        controller.addView(seekRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(80)));
        LinearLayout menuTipRow = new LinearLayout(this);
        menuTipRow.setOrientation(LinearLayout.HORIZONTAL);
        menuTipRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        menuTipRow.setPadding(sx(30), 0, sx(30), 0);
        menuTipRow.addView(iconView("menu_info", 30), new LinearLayout.LayoutParams(sx(30), sx(30)));
        TextView menuTip = stext("点击菜单进行更多操作", 30, 0xFF999999);
        LinearLayout.LayoutParams menuTipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        menuTipLp.leftMargin = sx(10);
        menuTipRow.addView(menuTip, menuTipLp);
        controller.addView(menuTipRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(70)));
        FrameLayout.LayoutParams controllerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(300), Gravity.BOTTOM);
        root.addView(controller, controllerLp);
        final boolean[] controllerVisible = {true};
        Runnable showController = () -> {
            controller.setVisibility(View.VISIBLE);
            titleBar.setVisibility(View.VISIBLE);
            controllerVisible[0] = true;
            mediaHandler.removeCallbacksAndMessages("hide_controller");
            mediaHandler.postAtTime(() -> {
                controller.setVisibility(View.GONE);
                titleBar.setVisibility(View.GONE);
                controllerVisible[0] = false;
            }, "hide_controller", android.os.SystemClock.uptimeMillis() + 5000);
        };
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && videoView != null) videoView.seekTo(progress);
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });

        final List<Subtitle>[] subs = new List[]{new ArrayList<>()};
        final MediaPlayer[] player = {null};
        final boolean[] loop = {false};
        String resumeKey = file != null ? "resume_" + file.getAbsolutePath().hashCode() : null;

        if (file != null) {
            String base = file.getName().replaceAll("\\.[^.]+$", "");
            File srt = new File(file.getParentFile(), base + ".srt");
            if (srt.exists()) subs[0] = parseSrt(srt);
        }

        if (uri != null) videoView.setVideoURI(uri);
        else videoView.setVideoPath(file.getAbsolutePath());

        videoView.setOnPreparedListener(mp -> {
            player[0] = mp;
            mp.setLooping(loop[0]);
            if (resumeKey != null) {
                int pos = prefs.getInt(resumeKey, 0);
                if (pos > 5000 && pos < mp.getDuration() - 10000) {
                    new AlertDialog.Builder(this).setTitle("继续播放")
                            .setMessage("上次播放到 " + Util.fmtDuration(pos) + "，是否继续？")
                            .setPositiveButton("继续", (d, w) -> { videoView.seekTo(pos); videoView.start(); })
                            .setNegativeButton("从头播放", (d, w) -> videoView.start())
                            .show();
                    return;
                }
            }
            videoView.start();
        });
        videoView.setOnErrorListener((mp, what, extra) -> {
            infoDialog("播放失败", "系统解码器无法播放此文件（格式/编码不受支持）。\n"
                    + "可尝试用其他播放器打开，或转换格式。\n错误码：" + what + "/" + extra);
            return true;
        });
        videoView.setOnCompletionListener(mp -> {
            if (resumeKey != null) prefs.edit().remove(resumeKey).apply();
            File nextFile = nextSibling(file, siblings);
            if (nextFile != null && prefs.getBoolean("auto_next_video", true)) {
                toast("自动播放下一集：" + nextFile.getName());
                replace(() -> showVideo(nextFile, null, nextFile.getName(), siblings));
            }
        });

        mediaTicker = new Runnable() {
            @Override public void run() {
                if (!mediaActive || videoView == null) return;
                try {
                    int pos = videoView.getCurrentPosition();
                    if (resumeKey != null && pos > 0) prefs.edit().putInt(resumeKey, pos).apply();
                    String cur = "";
                    for (Subtitle s : subs[0]) {
                        if (pos >= s.start && pos <= s.end) { cur = s.text; break; }
                        if (s.start > pos) break;
                    }
                    subtitleView.setText(cur);
                    int dur = videoView.getDuration();
                    if (dur > 0) {
                        seekBar.setMax(dur);
                        seekBar.setProgress(pos);
                        timeCurrent.setText(Util.fmtDuration(pos));
                        timeTotal.setText(Util.fmtDuration(dur));
                    }
                    playBtn.setText(videoView.isPlaying() ? "⏸" : "▶");
                } catch (Exception ignored) {}
                mediaHandler.postDelayed(this, 500);
            }
        };
        mediaHandler.postDelayed(mediaTicker, 500);

        Runnable togglePlay = () -> {
            if (videoView.isPlaying()) videoView.pause(); else videoView.start();
            playBtn.setText(videoView.isPlaying() ? "⏸" : "▶");
            showController.run();
        };
        playBtn.setOnClickListener(v -> togglePlay.run());
        prevBtn.setOnClickListener(v -> {
            videoView.seekTo(Math.max(0, videoView.getCurrentPosition() - 10000));
            showController.run();
        });
        nextBtn.setOnClickListener(v -> {
            File nf = nextSibling(file, siblings);
            if (nf != null) replace(() -> showVideo(nf, null, nf.getName(), siblings));
            else { videoView.seekTo(videoView.getCurrentPosition() + 10000); showController.run(); }
        });
        videoView.setOnClickListener(v -> {
            if (controllerVisible[0]) togglePlay.run(); else showController.run();
        });
        mediaMenuAction = () -> {
            List<Item> menu = new ArrayList<>();
            menu.add(menuItem("menu_info", "解码设置", () ->
                    infoDialog("解码设置", "当前使用系统硬件解码。\n如无法播放，可选择“其他播放器”打开。")));
            menu.add(menuItem("menu_list", "字幕设置", () -> {
                if (file == null || file.getParentFile() == null) { toast("无可用字幕"); return; }
                File[] srts = file.getParentFile().listFiles((d, n) -> n.toLowerCase(Locale.US).endsWith(".srt"));
                if (srts == null || srts.length == 0) { toast("同文件夹下没有 .srt 字幕"); return; }
                String[] names = new String[srts.length + 1];
                names[0] = "无字幕";
                for (int i = 0; i < srts.length; i++) names[i + 1] = srts[i].getName();
                new AlertDialog.Builder(this).setTitle("选择字幕").setItems(names, (d, w) -> {
                    subs[0] = w == 0 ? new ArrayList<>() : parseSrt(srts[w - 1]);
                    toast(w == 0 ? "已关闭字幕" : "字幕已加载：" + names[w]);
                }).show();
            }));
            menu.add(menuItem("menu_open", "倍速", () -> {
                String[] labels = {"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};
                float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
                new AlertDialog.Builder(this).setTitle("播放速度").setItems(labels, (d, w) -> {
                    try {
                        if (player[0] != null) player[0].setPlaybackParams(
                                player[0].getPlaybackParams().setSpeed(speeds[w]));
                        toast(labels[w]);
                    } catch (Exception e) { toast("此设备不支持倍速"); }
                }).show();
            }));
            menu.add(menuItem("menu_rescan", loop[0] ? "关闭循环" : "单集循环", () -> {
                loop[0] = !loop[0];
                if (player[0] != null) player[0].setLooping(loop[0]);
                toast(loop[0] ? "单集循环开" : "单集循环关");
            }));
            File nf2 = nextSibling(file, siblings);
            if (nf2 != null) {
                menu.add(menuItem("menu_open", "下一集", () ->
                        replace(() -> showVideo(nf2, null, nf2.getName(), siblings))));
            }
            if (file != null) {
                menu.add(menuItem("menu_share", "其他播放器", () -> openWith(file, "video/*")));
            }
            showMenuDrawer(menu);
        };
        showController.run();

        setCustomScreen("video", title, "", root);
        mediaActive = true;
        videoView.requestFocus();
    }

    File nextSibling(File file, List<File> siblings) {
        if (file == null || siblings == null) return null;
        int i = siblings.indexOf(file);
        if (i >= 0 && i + 1 < siblings.size()) return siblings.get(i + 1);
        return null;
    }

    void stopAudio() {
        if (audioPlayer != null) {
            try { audioPlayer.stop(); } catch (Exception ignored) {}
            audioPlayer.release();
            audioPlayer = null;
        }
    }

    void showAudio(List<File> queue, int startIndex) {
        stopAudio();
        mediaActive = true;
        final int[] idx = {Math.max(0, Math.min(startIndex, queue.size() - 1))};
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(sx(64), sx(64), sx(64), sx(64));
        TextView cover = text("🎵", 90, TEXT, false);
        cover.setGravity(Gravity.CENTER);
        root.addView(cover);
        TextView name = text("", 24, TEXT, true);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        TextView time = text("00:00 / 00:00", 16, SUB, false);
        time.setGravity(Gravity.CENTER);
        root.addView(time);
        SeekBar seek = new SeekBar(this);
        root.addView(seek, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        root.addView(bar);
        Button playBtn = headerButton("⏸ 暂停", null);
        final boolean[] seeking = {false};

        Runnable playCurrent = () -> {
            stopAudio();
            File f = queue.get(idx[0]);
            name.setText(f.getName());
            titleView.setText(f.getName());
            try {
                audioPlayer = new MediaPlayer();
                audioPlayer.setDataSource(f.getAbsolutePath());
                audioPlayer.prepare();
                seek.setMax(audioPlayer.getDuration());
                audioPlayer.setOnCompletionListener(mp -> {
                    idx[0] = (idx[0] + 1) % queue.size();
                    // restart via handler to avoid recursion depth issues
                    handler.post(() -> replace(() -> showAudio(queue, idx[0])));
                });
                audioPlayer.start();
                playBtn.setText("⏸ 暂停");
            } catch (Exception e) {
                infoDialog("播放失败", String.valueOf(e.getMessage()));
            }
        };
        playBtn.setOnClickListener(v -> {
            if (audioPlayer == null) return;
            if (audioPlayer.isPlaying()) { audioPlayer.pause(); playBtn.setText("▶ 播放"); }
            else { audioPlayer.start(); playBtn.setText("⏸ 暂停"); }
        });
        bar.addView(headerButton("⏮ 上一首", v -> { idx[0] = (idx[0] - 1 + queue.size()) % queue.size(); playCurrent.run(); }));
        bar.addView(playBtn);
        bar.addView(headerButton("下一首 ⏭", v -> { idx[0] = (idx[0] + 1) % queue.size(); playCurrent.run(); }));
        bar.addView(headerButton("播放列表", v -> {
            String[] names = new String[queue.size()];
            for (int i = 0; i < queue.size(); i++) names[i] = queue.get(i).getName();
            new AlertDialog.Builder(this).setTitle("播放列表").setItems(names, (d, w) -> {
                idx[0] = w; playCurrent.run();
            }).show();
        }));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {}
            public void onStartTrackingTouch(SeekBar s) { seeking[0] = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking[0] = false;
                if (audioPlayer != null) audioPlayer.seekTo(s.getProgress());
            }
        });
        mediaTicker = new Runnable() {
            @Override public void run() {
                if (!mediaActive) return;
                if (audioPlayer != null && !seeking[0]) {
                    try {
                        seek.setProgress(audioPlayer.getCurrentPosition());
                        time.setText(Util.fmtDuration(audioPlayer.getCurrentPosition())
                                + " / " + Util.fmtDuration(audioPlayer.getDuration()));
                    } catch (Exception ignored) {}
                }
                mediaHandler.postDelayed(this, 500);
            }
        };
        mediaHandler.postDelayed(mediaTicker, 500);
        playCurrent.run();
        setCustomScreen("audio", "音乐播放", (idx[0] + 1) + "/" + queue.size(), root);
        mediaActive = true;
    }

    void showText(File f) {
        mediaActive = true;
        ScrollView scroll = new ScrollView(this);
        TextView tv = text("正在读取…", 17, TEXT, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(sx(40), sx(40), sx(40), sx(40));
        tv.setTextIsSelectable(true);
        scroll.addView(tv);
        setCustomScreen("text", f.getName(), Util.fmtSize(f.length()), scroll);
        mediaActive = true;
        executor.execute(() -> {
            String content;
            try {
                long limit = 512 * 1024;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(
                        new FileInputStream(f), StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n; long total = 0;
                    while ((n = br.read(buf)) > 0 && total < limit) {
                        sb.append(buf, 0, n);
                        total += n;
                    }
                    if (f.length() > limit) sb.append("\n\n…（文件过大，仅显示前 512KB）");
                }
                content = sb.toString();
            } catch (Exception e) {
                content = "读取失败：" + e.getMessage();
            }
            final String c = content;
            handler.post(() -> tv.setText(c));
        });
    }

    // ------------------------------------------------------------ LAN / SMB / DLNA
    JSONArray savedSmbDevices() {
        try { return new JSONArray(prefs.getString("smb_devices", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    void showLan() {
        List<Item> list = new ArrayList<>();
        list.add(new Item("扫描局域网", "查找 SMB 共享设备", "@menu_search", this::scanLan));
        list.add(new Item("手动添加", "输入 IP 地址", "@menu_new_folder", () -> smbAddDialog("")));
        list.add(new Item("DLNA 设备", "投屏与媒体服务器", "@smb_icon", this::scanUpnp));
        JSONArray devices = savedSmbDevices();
        for (int i = 0; i < devices.length(); i++) {
            JSONObject d = devices.optJSONObject(i);
            if (d == null) continue;
            String ip = d.optString("ip"), user = d.optString("user"), pass = d.optString("pass");
            Item it = new Item(ip, user.isEmpty() ? "访客访问" : "用户：" + user, "@smb_icon",
                    () -> go(() -> showSmb("smb://" + ip + "/", user, pass)));
            it.longAction = () -> confirmDialog("删除设备", "删除已保存设备 " + ip + "？", () -> {
                JSONArray arr = savedSmbDevices();
                JSONArray keep = new JSONArray();
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject o = arr.optJSONObject(j);
                    if (o != null && !o.optString("ip").equals(ip)) keep.put(o);
                }
                prefs.edit().putString("smb_devices", keep.toString()).apply();
                refresh();
            });
            list.add(it);
        }
        list.add(new Item("使用说明", "电脑开启文件夹共享后，即可在此浏览并下载/播放文件", "ℹ️", () ->
                infoDialog("家庭网络", "1. 电脑与电视连接同一 Wi-Fi/局域网\n"
                        + "2. 在电脑上右键文件夹 → 属性 → 共享\n"
                        + "3. 在此扫描或手动输入电脑 IP\n"
                        + "4. 如需密码，输入电脑的用户名和密码\n\n"
                        + "支持 SMB1/SMB2/SMB3。")));
        gridColumns = 4;
        setScreen("lan", "家庭网络", "", list, true);
    }

    void addSmbDialog() { smbAddDialog(""); }
    void smbAddDialog(String presetIp) {
        // smb_add_dialog: 900x520, title40 marginTop22, dividers margins16,
        // IP label36 marginLeft66, edit marginLeft24/right66, tip30, buttons 300x100 text30
        Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout col = dialogCol();
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = stext("输入设备地址", 40, Color.WHITE);
        LinearLayout.LayoutParams titleLp = wrapLp();
        titleLp.topMargin = sx(22);
        col.addView(title, titleLp);
        col.addView(dialogDivider(16));
        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView ipLabel = stext("设备地址", 36, 0xFFF0F0F0);
        LinearLayout.LayoutParams ipLabelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, sx(90));
        ipLabelLp.leftMargin = sx(66);
        ipLabel.setGravity(Gravity.CENTER_VERTICAL);
        ipRow.addView(ipLabel, ipLabelLp);
        EditText ipEt = styledEdit("", presetIp.isEmpty() ? "192.168." : presetIp, false);
        ipEt.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(0, sx(90), 1);
        ipLp.leftMargin = sx(24);
        ipLp.rightMargin = sx(66);
        ipRow.addView(ipEt, ipLp);
        LinearLayout.LayoutParams ipRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ipRowLp.topMargin = sx(38);
        col.addView(ipRow, ipRowLp);
        TextView tip = stext("例如: 192.168.1.100", 30, 0xFFA1A1A1);
        LinearLayout.LayoutParams tipLp = wrapLp();
        tipLp.gravity = Gravity.LEFT;
        tipLp.leftMargin = sx(66 + 144 + 24);
        col.addView(tip, tipLp);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER);
        Button cancel = dialogButton("取消");
        cancel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30 * uiScale());
        cancel.setLayoutParams(new LinearLayout.LayoutParams(sx(300), sx(100)));
        cancel.setOnClickListener(v -> d.dismiss());
        btns.addView(cancel);
        Button confirm = dialogButton("添加");
        confirm.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30 * uiScale());
        LinearLayout.LayoutParams confLp = new LinearLayout.LayoutParams(sx(300), sx(100));
        confLp.leftMargin = sx(56);
        confirm.setOnClickListener(v -> {
            String ip = ipEt.getText().toString().trim()
                    .replace("smb://", "").replaceAll("/.*$", "");
            if (!ip.matches("[0-9a-zA-Z.\\-]+")) { toast("设备地址格式不对"); return; }
            d.dismiss();
            smbLoginDialog(ip);
        });
        btns.addView(confirm, confLp);
        LinearLayout.LayoutParams btnsLp = wrapLp();
        btnsLp.topMargin = sx(70);
        col.addView(btns, btnsLp);
        ipEt.setId(View.generateViewId());
        confirm.setId(View.generateViewId());
        ipEt.setNextFocusDownId(confirm.getId()); // smb_ip nextFocusDown=btn_confirm
        d.setContentView(col, new ViewGroup.LayoutParams(sx(900), sx(520)));
        d.show();
        ipEt.requestFocus();
    }

    LinearLayout dialogCol() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0B2E6B, 0xFF0A4A9E});
        bg.setStroke(Math.max(1, sx(2)), 0xFF38A9FE);
        col.setBackground(bg);
        return col;
    }
    LinearLayout.LayoutParams wrapLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    View dialogDivider(int sideMargin) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        View a = new View(this);
        a.setBackgroundColor(0xFF242424);
        wrap.addView(a, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(1))));
        View b = new View(this);
        b.setBackgroundColor(0xFF626262);
        wrap.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, sx(1))));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = sx(sideMargin);
        lp.rightMargin = sx(sideMargin);
        lp.topMargin = sx(22);
        wrap.setLayoutParams(lp);
        return wrap;
    }

    void smbLoginDialog(String ip) {
        // smb_dialog: 730x660, title40 top22, tip28 #F0F0F0 width612 top38,
        // edits 612x90 top40/60, login button 306x104 top70
        Dialog d = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout col = dialogCol();
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView title = stext("用户登录", 40, Color.WHITE);
        LinearLayout.LayoutParams titleLp = wrapLp();
        titleLp.topMargin = sx(22);
        col.addView(title, titleLp);
        col.addView(dialogDivider(59));
        TextView tip = stext("该设备设置了密码, 请输入密码登录。", 28, 0xFFF0F0F0);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(sx(612),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = sx(38);
        col.addView(tip, tipLp);
        EditText userEt = styledEdit("用户名", "", false);
        LinearLayout.LayoutParams userLp = new LinearLayout.LayoutParams(sx(612), sx(90));
        userLp.topMargin = sx(40);
        col.addView(userEt, userLp);
        EditText passEt = styledEdit("密码", "", true);
        LinearLayout.LayoutParams passLp = new LinearLayout.LayoutParams(sx(612), sx(90));
        passLp.topMargin = sx(60);
        col.addView(passEt, passLp);
        Button login = dialogButton("登录");
        LinearLayout.LayoutParams loginLp = new LinearLayout.LayoutParams(sx(306), sx(104));
        loginLp.topMargin = sx(70);
        login.setOnClickListener(v -> {
            String user = userEt.getText().toString().trim();
            String pass = passEt.getText().toString();
            JSONArray arr = savedSmbDevices();
            boolean exists = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && o.optString("ip").equals(ip)) exists = true;
            }
            if (!exists) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("ip", ip); o.put("user", user); o.put("pass", pass);
                    arr.put(o);
                    prefs.edit().putString("smb_devices", arr.toString()).apply();
                } catch (Exception ignored) {}
            }
            d.dismiss();
            go(() -> showSmb("smb://" + ip + "/", user, pass));
        });
        col.addView(login, loginLp);
        d.setContentView(col, new ViewGroup.LayoutParams(sx(730), sx(660)));
        d.show();
        userEt.requestFocus();
    }

    void scanLan() {
        String ip = Util.localIp(this);
        int lastDot = ip.lastIndexOf('.');
        if (lastDot < 0) { toast("未连接局域网"); return; }
        String prefix = ip.substring(0, lastDot + 1);
        runAsync("正在扫描局域网", cancelled -> {
            List<String> found = Collections.synchronizedList(new ArrayList<>());
            ExecutorService pool = Executors.newFixedThreadPool(32);
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 1; i < 255; i++) {
                final String host = prefix + i;
                if (host.equals(ip)) continue;
                futures.add(pool.submit(() -> {
                    if (cancelled.get()) return;
                    try (Socket s = new Socket()) {
                        s.connect(new java.net.InetSocketAddress(host, 445), 350);
                        found.add(host);
                    } catch (Exception ignored) {}
                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                try { f.get(); } catch (Exception ignored) {}
            }
            pool.shutdown();
            Collections.sort(found);
            return found;
        }, found -> {
            List<Item> list = new ArrayList<>();
            if (found.isEmpty()) list.add(new Item("未发现 SMB 设备", "请确认电脑已开启文件共享，且与电视在同一网络", "📭", null));
            for (String host : found) {
                list.add(new Item(host, "点击浏览共享", "@smb_icon",
                        () -> go(() -> showSmb("smb://" + host + "/", "", ""))));
                list.get(list.size() - 1).longAction = () -> smbAddDialog(host);
            }
            go(() -> { gridColumns = 4; setScreen("lan", "家庭网络", "", list, true); });
        });
    }

    void showSmb(String url, String user, String pass) {
        runAsync("正在打开 " + url, cancelled -> Smb.list(url, user, pass), entries -> {
            List<Item> list = new ArrayList<>();
            if (entries.isEmpty()) list.add(new Item("没有共享内容", "可能需要用户名密码，长按设备重新添加", "📭", null));
            for (Smb.Entry e : entries) {
                if (e.directory) {
                    list.add(new Item(e.name, "文件夹", "@smb_icon",
                            () -> go(() -> showSmb(e.url, user, pass))));
                } else {
                    Item it = new Item(e.name, Util.fmtSize(e.size) + " · " + Util.fmtDate(e.modified),
                            Util.iconFor(new File(e.name)), () -> smbFileDialog(e, user, pass));
                    list.add(it);
                }
            }
            setScreen("smb", "家庭网络", url, list, true);
        });
    }

    void smbFileDialog(Smb.Entry e, String user, String pass) {
        String[] options = {"下载到电视", "下载并打开", "属性"};
        new AlertDialog.Builder(this).setTitle(e.name).setItems(options, (d, w) -> {
            if (w == 2) {
                infoDialog("属性", "名称：" + e.name + "\n位置：" + e.url
                        + "\n大小：" + Util.fmtSize(e.size) + "\n修改时间：" + Util.fmtDate(e.modified));
                return;
            }
            File dir = new File(Util.downloadDir(this), "SMB");
            File dst = Util.uniqueFile(dir, Util.sanitize(e.name));
            ProgressDialog pd = progressDialog("正在下载");
            AtomicBoolean cancelled = new AtomicBoolean(false);
            pd.setOnCancelListener(dlg -> cancelled.set(true));
            pd.show();
            executor.execute(() -> {
                String error = null;
                try {
                    Smb.download(e.url, user, pass, dst, new Util.Progress() {
                        public void onProgress(long done, long total, String name) {
                            handler.post(() -> pd.setMessage(name + " "
                                    + (total > 0 ? done * 100 / total + "%" : Util.fmtSize(done))));
                        }
                        public boolean isCancelled() { return cancelled.get(); }
                    });
                } catch (Exception ex) { error = ex.getMessage(); }
                final String err = error;
                handler.post(() -> {
                    try { pd.dismiss(); } catch (Exception ignored) {}
                    if (err != null) infoDialog("下载失败", err);
                    else if (w == 1) openFile(dst, null);
                    else toast("已下载到 " + dst.getAbsolutePath());
                });
            });
        }).show();
    }

    void scanUpnp() {
        runAsync("正在扫描 DLNA 设备", cancelled -> {
            Map<String, String> found = new LinkedHashMap<>();
            String search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                    + "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n";
            try (MulticastSocket socket = new MulticastSocket()) {
                socket.setSoTimeout(3000);
                InetAddress group = InetAddress.getByName("239.255.255.250");
                byte[] data = search.getBytes(StandardCharsets.UTF_8);
                socket.send(new DatagramPacket(data, data.length, group, 1900));
                byte[] buf = new byte[4096];
                long end = System.currentTimeMillis() + 3500;
                while (System.currentTimeMillis() < end && !cancelled.get()) {
                    try {
                        DatagramPacket packet = new DatagramPacket(buf, buf.length);
                        socket.receive(packet);
                        String resp = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
                        String location = "", server = "";
                        for (String line : resp.split("\r\n")) {
                            String lower = line.toLowerCase(Locale.US);
                            if (lower.startsWith("location:")) location = line.substring(9).trim();
                            if (lower.startsWith("server:")) server = line.substring(7).trim();
                        }
                        String host = packet.getAddress().getHostAddress();
                        if (!found.containsKey(host)) found.put(host, (server + "\n" + location).trim());
                    } catch (java.net.SocketTimeoutException e) {
                        break;
                    }
                }
            }
            return found;
        }, found -> {
            List<Item> list = new ArrayList<>();
            if (found.isEmpty()) list.add(new Item("未发现 DLNA/UPnP 设备", "请确认设备已开启 DLNA 且在同一局域网", "📭", null));
            for (Map.Entry<String, String> e : found.entrySet()) {
                list.add(new Item(e.getKey(), e.getValue().replace("\n", " · "), "📡",
                        () -> infoDialog(e.getKey(), e.getValue())));
            }
            go(() -> setScreen("upnp", "DLNA 设备", found.size() + " 台", list, false));
        });
    }

    // ------------------------------------------------------------ FTP shared disk
    void ftpSettingsDialog() {
        List<Item> list = new ArrayList<>();
        String user = prefs.getString("ftp_user", "tv");
        int port = Servers.ftpPort(this);
        list.add(new Item("FTP 用户名", user, "@menu_info", () ->
                inputDialog("FTP 用户名", "用户名", user, false, v -> {
                    if (!v.isEmpty()) prefs.edit().putString("ftp_user", v).apply();
                    ftpSettingsDialog();
                })));
        list.add(new Item("FTP 密码", "••••", "@menu_info", () ->
                inputDialog("FTP 密码", "密码", prefs.getString("ftp_pass", "tv"), true, v -> {
                    prefs.edit().putString("ftp_pass", v).apply();
                    toast("密码已更新，重启服务后生效");
                })));
        list.add(new Item("FTP 端口", String.valueOf(port), "@menu_info", () ->
                inputDialog("FTP 端口", "端口", String.valueOf(port), false, v -> {
                    try {
                        int pp = Integer.parseInt(v);
                        if (pp < 1024 || pp > 65535) throw new Exception();
                        prefs.edit().putInt("ftp_port", pp).apply();
                        toast("端口已更新，重启服务后生效");
                    } catch (Exception e) { toast("端口无效"); }
                })));
        list.add(new Item("允许匿名访问", prefs.getBoolean("ftp_anonymous", false) ? "开" : "关", "@main_lan", () -> {
            prefs.edit().putBoolean("ftp_anonymous", !prefs.getBoolean("ftp_anonymous", false)).apply();
            ftpSettingsDialog();
        }));
        list.add(new Item("开机自动启动服务", prefs.getBoolean("auto_start_servers", false) ? "开" : "关", "@menu_rescan", () -> {
            prefs.edit().putBoolean("auto_start_servers", !prefs.getBoolean("auto_start_servers", false)).apply();
            ftpSettingsDialog();
        }));
        showMenuDrawer(list);
    }

    void showFtp() {
        boolean running = Servers.ftpRunning();
        String ip = Util.localIp(this);
        int port = Servers.ftpPort(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView pre = stext("将当前磁盘共享到家庭网络。", 40, Color.WHITE);
        pre.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams preLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        preLp.topMargin = sx(65);
        root.addView(pre, preLp);
        TextView instruction = stext("请在电脑上“我的电脑”的地址栏中输入：", 40, Color.WHITE);
        instruction.setGravity(Gravity.CENTER);
        root.addView(instruction);
        TextView address = stext(running ? "ftp://" + ip + ":" + port : "服务未启动", 40, 0xFFFFC52A);
        address.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addrLp.topMargin = sx(36);
        root.addView(address, addrLp);
        if (running) {
            TextView cred = stext("用户名：" + prefs.getString("ftp_user", "tv")
                    + "    密码：" + prefs.getString("ftp_pass", "tv"), 32, SUB);
            cred.setGravity(Gravity.CENTER);
            root.addView(cred);
        }
        ImageView pic = iconView("remote_pic", 403);
        LinearLayout.LayoutParams picLp = new LinearLayout.LayoutParams(sx(454), sx(403));
        picLp.topMargin = sx(100);
        root.addView(pic, picLp);
        FrameLayout btn = tile(0xFF32A6F7, 410, 110, () -> {
            try {
                if (running) Servers.stopFtp(this); else Servers.startFtp(this);
            } catch (Exception e) { infoDialog("启动失败", e.getMessage()); }
            refresh();
        });
        TextView btnTv = stext(running ? "停止服务" : "启动服务", 36, Color.WHITE);
        btnTv.setGravity(Gravity.CENTER);
        btn.addView(btnTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(sx(410), sx(110));
        btnLp.topMargin = sx(50);
        root.addView(btn, btnLp);
        TextView tip = stext("按菜单键进行共享设置", 28, SUB);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tipLp.topMargin = sx(24);
        root.addView(tip, tipLp);
        setCustomScreen("ftp", "共享磁盘", "", root);
        btn.requestFocus();
    }

    // ------------------------------------------------------------ HTTP upload / multi-screen / remote
    View serverInfoView(String title, String url, String desc, boolean running, Runnable toggle) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(sx(60), sx(30), sx(60), sx(30));
        TextView d = stext(desc, 36, Color.WHITE);
        d.setGravity(Gravity.CENTER);
        root.addView(d);
        if (running) {
            TextView urlView = stext(url, 40, 0xFFFFAE00);
            urlView.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            urlLp.topMargin = sx(30);
            root.addView(urlView, urlLp);
            Bitmap qr = Util.qr(url, 640);
            if (qr != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setBackgroundColor(Color.WHITE);
                iv.setPadding(sx(16), sx(16), sx(16), sx(16));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sx(380), sx(380));
                lp.topMargin = sx(36);
                root.addView(iv, lp);
            }
            TextView code = stext("访问码：" + Servers.accessCode(this)
                    + "（保持手机/电脑与电视在同一网络）", 30, SUB);
            code.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            codeLp.topMargin = sx(24);
            root.addView(code, codeLp);
        }
        FrameLayout btn = tile(0xFF32A6F7, 410, 110, toggle);
        TextView btnTv = stext(running ? "停止服务" : "启动服务", 36, Color.WHITE);
        btnTv.setGravity(Gravity.CENTER);
        btn.addView(btnTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(sx(410), sx(110));
        blp.topMargin = sx(40);
        root.addView(btn, blp);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        btn.post(btn::requestFocus);
        return scroll;
    }

    void toggleHttp() {
        try {
            if (Servers.httpRunning()) Servers.stopHttp(this);
            else Servers.startHttp(this);
        } catch (Exception e) {
            infoDialog("启动失败", "端口可能被占用：" + e.getMessage());
        }
        refresh();
    }

    String httpUrl(String path) {
        return "http://" + Util.localIp(this) + ":" + Servers.httpPort(this) + path
                + "?code=" + Servers.accessCode(this);
    }

    void showUpload() {
        boolean running = Servers.httpRunning();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(sx(110), sx(30), sx(110), 0);
        head.addView(stext("请在电脑/手机浏览器输入以下地址:", 40, Color.WHITE));
        TextView addr = stext(running ? httpUrl("/") : "服务未启动", 40, 0xFFFFAE00);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addrLp.leftMargin = sx(20);
        head.addView(addr, addrLp);
        root.addView(head);
        root.addView(serverInfoView("快速传输", httpUrl("/"),
                "将电脑或手机中的安装包、图片、音乐和视频等传输到电视上"
                        + "\n请保持电脑、手机与电视在同一网络下", running, this::toggleHttp),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        FrameLayout received = tile(0xFF0B91FF, 520, 110, () -> go(() -> showDir(Util.uploadDir(this))));
        TextView receivedTv = stext("已传输文件", 36, Color.WHITE);
        receivedTv.setGravity(Gravity.CENTER);
        received.addView(receivedTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(sx(520), sx(110));
        recLp.gravity = Gravity.CENTER_HORIZONTAL;
        recLp.bottomMargin = sx(30);
        root.addView(received, recLp);
        setCustomScreen("upload", "快速传输", "", root);
    }

    void showMultiScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        root.setPadding(0, sx(150), 0, 0); // activity_air_drop marginTop150 below action bar
        Object[][] cards = {
                {0xFF16D477, "air_wechat", "微信推送", "微信推送视频、软件", (Runnable) () -> go(this::showPush)},
                {0xFF00AFFF, "air_upload", "快速传输", "电脑传送文件到电视", (Runnable) () -> go(this::showUpload)},
                {0xFFEA9A00, "air_download", "远程下载", "电视变身挂机神器", (Runnable) () -> go(this::showDownloads)},
        };
        View first = null;
        int cardIndex = 0;
        for (Object[] card : cards) {
            FrameLayout t = tile((Integer) card[0], 400, 600, (Runnable) card[4]);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView iv = iconView((String) card[1], 180);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(sx(180), sx(180));
            ivLp.topMargin = sx(100);
            col.addView(iv, ivLp);
            TextView title = stext((String) card[2], 40, Color.WHITE);
            title.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.topMargin = sx(130);
            col.addView(title, titleLp);
            t.addView(col, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            TextView desc = stext((String) card[3], 32, Color.WHITE);
            desc.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams descLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            descLp.bottomMargin = sx(44);
            t.addView(desc, descLp);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(sx(400), sx(600));
            tLp.leftMargin = sx(75);
            tLp.rightMargin = sx(75);
            root.addView(t, tLp);
            if (cardIndex++ == 1) first = t; // AirDropActivity initial focus: upload
        }
        setCustomScreen("multiscreen", "多屏互动", "", root);
        if (first != null) first.requestFocus();
    }

    void showPush() {
        boolean running = Servers.httpRunning();
        String last = prefs.getString("last_push_text", "");
        View view = serverInfoView("微信推送", httpUrl("/"),
                "手机扫码后可推送文件、下载链接和文字到电视"
                        + (last.isEmpty() ? "" : "\n最近推送：" + last),
                running, this::toggleHttp);
        setCustomScreen("push", "微信推送", "", view);
    }

    void showRemote() {
        // activity_remote: instruction40 top65, ip40 #FFC52A marginTop36,
        // pic454x403 marginTop100, button410x110 marginTop50 text36
        boolean running = Servers.httpRunning();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView pre = stext("将当前磁盘共享到家庭网络。", 40, Color.WHITE);
        pre.setGravity(Gravity.CENTER);
        pre.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams preLp = wrapLp();
        preLp.topMargin = sx(65);
        root.addView(pre, preLp);
        TextView instruction = stext("手机扫码打开网页遥控器，可控制方向、确定、返回、主页和音量", 40, Color.WHITE);
        instruction.setGravity(Gravity.CENTER);
        root.addView(instruction);
        TextView address = stext(running ? httpUrl("/") : "服务未启动", 40, 0xFFFFC52A);
        address.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams addrLp = wrapLp();
        addrLp.topMargin = sx(36);
        root.addView(address, addrLp);
        FrameLayout picWrap = new FrameLayout(this);
        ImageView pic = iconView("remote_pic", 454);
        picWrap.addView(pic, new FrameLayout.LayoutParams(sx(454), sx(403), Gravity.CENTER));
        if (running) {
            Bitmap qr = Util.qr(httpUrl("/"), 640);
            if (qr != null) {
                ImageView qrIv = new ImageView(this);
                qrIv.setImageBitmap(qr);
                qrIv.setBackgroundColor(Color.WHITE);
                qrIv.setPadding(sx(10), sx(10), sx(10), sx(10));
                FrameLayout.LayoutParams qrLp = new FrameLayout.LayoutParams(sx(300), sx(300),
                        Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                qrLp.rightMargin = sx(160);
                picWrap.addView(qrIv, qrLp);
            }
        }
        LinearLayout.LayoutParams picLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(403));
        picLp.topMargin = sx(60);
        root.addView(picWrap, picLp);
        FrameLayout btn = tile(0xFF32A6F7, 410, 110, this::toggleHttp);
        TextView btnTv = stext(running ? "停止服务" : "启动服务", 36, Color.WHITE);
        btnTv.setGravity(Gravity.CENTER);
        btn.addView(btnTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(sx(410), sx(110));
        btnLp.topMargin = sx(50);
        root.addView(btn, btnLp);
        setCustomScreen("remote", "遥控器", running ? "服务运行中" : "服务未启动", root);
        btn.requestFocus();
    }

    void dispatchRemoteKey(String key) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        switch (key) {
            case "VOL_UP":
                if (am != null) am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                return;
            case "VOL_DOWN":
                if (am != null) am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                return;
            case "MUTE":
                if (am != null) am.adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
                return;
            case "HOME":
                try {
                    Intent home = new Intent(Intent.ACTION_MAIN);
                    home.addCategory(Intent.CATEGORY_HOME);
                    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(home);
                } catch (Exception ignored) {}
                return;
            case "BACK":
                onBackPressed();
                return;
        }
        int code;
        switch (key) {
            case "UP": code = KeyEvent.KEYCODE_DPAD_UP; break;
            case "DOWN": code = KeyEvent.KEYCODE_DPAD_DOWN; break;
            case "LEFT": code = KeyEvent.KEYCODE_DPAD_LEFT; break;
            case "RIGHT": code = KeyEvent.KEYCODE_DPAD_RIGHT; break;
            case "MENU": code = KeyEvent.KEYCODE_MENU; break;
            default: code = KeyEvent.KEYCODE_DPAD_CENTER; break;
        }
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Override public void onRemoteKey(String key) {
        handler.post(() -> dispatchRemoteKey(key));
    }

    @Override public void onUpload(File f) {
        handler.post(() -> {
            toast("文件接收成功：" + f.getName());
            if (screen.equals("upload") || screen.equals("push")) refresh();
        });
    }

    @Override public void onPushText(String text) {
        handler.post(() -> new AlertDialog.Builder(this)
                .setTitle("📺 多屏推送").setMessage(text)
                .setPositiveButton("确定", null).show());
    }

    // ------------------------------------------------------------ downloads UI
    void addDownloadDialog() {
        inputDialog("新建下载", "https://…", "", false, url -> {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                Downloads.get(this).add(url);
                toast("已添加到下载队列");
                downloadsTabCompleted = false;
            } else if (url.startsWith("magnet:") || url.endsWith(".torrent")) {
                infoDialog("BT/磁力下载", "本版本未包含 BT 下载内核，暂不支持磁力/种子下载。"
                        + "可先在电脑下载后用“快速传输”传到电视。");
            } else {
                toast("请输入有效的 http/https 链接");
            }
            refresh();
        });
    }

    void showDownloads() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(sx(64), sx(42), 0, 0); // title bar marginTop162, height72
        TextView activeTab = stext("进行中", 36, downloadsTabCompleted ? SUB : Color.WHITE);
        activeTab.setGravity(Gravity.CENTER);
        activeTab.setBackground(tileBg(downloadsTabCompleted ? Color.TRANSPARENT : 0xFF0B91FF));
        addHover(activeTab);
        activeTab.setOnClickListener(v -> { downloadsTabCompleted = false; refresh(); });
        tabs.addView(activeTab, new LinearLayout.LayoutParams(sx(254), sx(72)));
        TextView doneTab = stext("已完成", 36, downloadsTabCompleted ? Color.WHITE : SUB);
        doneTab.setGravity(Gravity.CENTER);
        doneTab.setBackground(tileBg(downloadsTabCompleted ? 0xFF0B91FF : Color.TRANSPARENT));
        addHover(doneTab);
        doneTab.setOnClickListener(v -> { downloadsTabCompleted = true; refresh(); });
        tabs.addView(doneTab, new LinearLayout.LayoutParams(sx(254), sx(72)));
        LinearLayout help = new LinearLayout(this);
        help.setOrientation(LinearLayout.HORIZONTAL);
        help.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        help.addView(iconView("menu_info", 30), new LinearLayout.LayoutParams(sx(30), sx(30)));
        TextView tip = stext("按左右键切换页面", 30, SUB);
        LinearLayout.LayoutParams tipLp = wrapLp();
        tipLp.leftMargin = sx(16);
        help.addView(tip, tipLp);
        LinearLayout.LayoutParams helpLp = new LinearLayout.LayoutParams(
                0, sx(72), 1);
        helpLp.rightMargin = sx(140);
        tabs.addView(help, helpLp);
        root.addView(tabs);

        List<Item> list = new ArrayList<>();
        for (Downloads.Task t : Downloads.get(this).tasks()) {
            boolean done = t.status == Downloads.DONE;
            if (done != downloadsTabCompleted) continue;
            Item it = new Item(t.name,
                    (t.path != null ? t.path : t.url) + "        " + t.statusText(),
                    done ? "@menu_select" : t.status == Downloads.FAILED ? "@menu_cancel" : "@main_down",
                    () -> downloadTaskMenu(t));
            if (t.total > 0) it.progress = (int) (t.done * 100 / t.total);
            it.longAction = () -> downloadTaskMenu(t);
            list.add(it);
        }
        if (list.isEmpty()) {
            list.add(new Item(downloadsTabCompleted ? "暂无已完成任务" : "暂无下载任务",
                    "按菜单键新建下载，或开启远程提交："
                            + (Servers.httpRunning() ? httpUrl("/") : "未开启"),
                    "@empty_icon", this::addDownloadDialog));
        }
        items.clear();
        items.addAll(list);
        adapter.notifyDataSetChanged();
        detach(listView);
        // layout_down_listview: padding90/90, paddingBottom73, list marginTop120 in pager at260
        listView.setPadding(sx(90), 0, sx(90), sx(73));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        listLp.topMargin = sx(146);
        root.addView(listView, listLp);
        // detach listView from previous parent if needed
        setCustomScreen("downloads", "下载管理", "", root);
        int sel = Math.max(0, Math.min(focusedIndex, Math.max(0, list.size() - 1)));
        focusedIndex = sel;
        listView.setSelection(sel);
        listView.requestFocus();
        reapplyItemFocusScale();
        updateBottomInfo();
    }

    void downloadTaskMenu(Downloads.Task t) {
        // layout_down_menu bottom bar: 暂停/开始/删除/进入/使用教程/清空任务
        java.util.List<String[]> defs = new ArrayList<>();
        java.util.List<Runnable> actions = new ArrayList<>();
        if (t.status == Downloads.DOWNLOADING) {
            defs.add(new String[]{"menu_cancel", "暂停"});
            actions.add(() -> { closeMenu(); Downloads.get(this).pause(t); refresh(); });
        }
        if (t.status == Downloads.PAUSED || t.status == Downloads.FAILED) {
            defs.add(new String[]{"menu_open", "开始"});
            actions.add(() -> { closeMenu(); Downloads.get(this).start(t); refresh(); });
        }
        defs.add(new String[]{"menu_delete", "删除"});
        actions.add(() -> { closeMenu(); Downloads.get(this).delete(t, false); refresh(); });
        if (t.status == Downloads.DONE) {
            defs.add(new String[]{"menu_open", "进入"});
            actions.add(() -> { closeMenu(); openFile(new File(t.path), null); });
        }
        defs.add(new String[]{"menu_info", "使用教程"});
        actions.add(() -> { closeMenu(); go(() -> showGuide("download")); });
        defs.add(new String[]{"menu_cancel", "清空任务"});
        actions.add(() -> { closeMenu(); Downloads.get(this).clearFinished(); refresh(); });
        showBottomMenu(defs.toArray(new String[0][]), actions.toArray(new Runnable[0]));
    }

    @Override public void onChanged() {
        handler.post(() -> {
            if (screen.equals("downloads")) refresh();
        });
    }

    // ------------------------------------------------------------ clean
    static class CleanEntry {
        File file;
        String category;
        long size;
        boolean checked;
        CleanEntry(File f, String c, long s, boolean ch) { file = f; category = c; size = s; checked = ch; }
    }

    List<CleanEntry> cleanEntries = new ArrayList<>();

    void showClean() {
        runAsync("正在扫描", cancelled -> scanClean(cancelled), entries -> {
            cleanEntries = entries;
            renderClean();
        });
    }

    void renderClean() {
        long totalSize = 0, selectedSize = 0;
        int selectedCount = 0;
        Map<String, long[]> byCategory = new LinkedHashMap<>(); // size, count, checkedCount
        for (CleanEntry e : cleanEntries) {
            totalSize += e.size;
            if (e.checked) { selectedSize += e.size; selectedCount++; }
            long[] agg = byCategory.get(e.category);
            if (agg == null) { agg = new long[3]; byCategory.put(e.category, agg); }
            agg[0] += e.size; agg[1]++; if (e.checked) agg[2]++;
        }
        final long selSize = selectedSize;
        final int selCount = selectedCount;
        FrameLayout root = new FrameLayout(this);
        // Left circle
        FrameLayout circleWrap = new FrameLayout(this);
        int pct = totalSize > 0 ? (int) (selectedSize * 100 / totalSize) : 0;
        RingView ring = new RingView(this, pct);
        circleWrap.addView(ring, new FrameLayout.LayoutParams(sx(584), sx(584)));
        LinearLayout circleText = new LinearLayout(this);
        circleText.setOrientation(LinearLayout.VERTICAL);
        circleText.setGravity(Gravity.CENTER);
        TextView state = stext(cleanEntries.isEmpty() ? "很干净" : "扫描完成", 78, Color.WHITE);
        state.setGravity(Gravity.CENTER);
        circleText.addView(state);
        circleWrap.addView(circleText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams circleLp = new FrameLayout.LayoutParams(sx(584), sx(584),
                Gravity.LEFT | Gravity.TOP);
        circleLp.leftMargin = sx(228);
        circleLp.topMargin = sx(80); // marginTop200 from screen top
        root.addView(circleWrap, circleLp);
        // Right panel
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.BOTTOM);
        TextView countTv = stext("共扫描" + cleanEntries.size() + "项", 36, Color.WHITE);
        headRow.addView(countTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        String[] sizeParts = Util.fmtSize(totalSize).split(" ", 2);
        TextView headSize = stext(sizeParts[0], 80, Color.WHITE);
        headRow.addView(headSize);
        if (sizeParts.length > 1) {
            TextView headUnit = stext(sizeParts[1], 36, Color.WHITE);
            LinearLayout.LayoutParams unitLp = wrapLp();
            unitLp.leftMargin = sx(16);
            headRow.addView(headUnit, unitLp);
        }
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(sx(630), sx(100));
        headLp.leftMargin = sx(32);
        panel.addView(headRow, headLp);
        View line1 = new View(this);
        line1.setBackgroundColor(0xFFACB8F3);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                sx(630), Math.max(1, sx(1)));
        lineLp.leftMargin = sx(32);
        lineLp.topMargin = sx(20);
        panel.addView(line1, lineLp);
        List<Item> catItems = new ArrayList<>();
        for (Map.Entry<String, long[]> e : byCategory.entrySet()) {
            String cat = e.getKey();
            long[] agg = e.getValue();
            Item it = new Item(cat + " (" + agg[1] + ")", Util.fmtSize(agg[0]), "@main_clear", () -> {
                boolean allChecked = agg[2] == agg[1];
                for (CleanEntry ce : cleanEntries) if (ce.category.equals(cat)) ce.checked = !allChecked;
                renderClean();
            });
            it.checked = agg[2] > 0;
            it.longAction = () -> showCleanDetail(cat, true);
            catItems.add(it);
        }
        catItems.add(new Item("内存清理", memoryInfo(), "@menu_info", () ->
                infoDialog("内存清理", memoryInfo() + "\n\nAndroid 9+ 不允许普通应用强制结束其他应用。")));
        catItems.add(new Item("重新扫描", "", "@menu_rescan", this::showClean));
        ListView catList = new ListView(this);
        catList.setDividerHeight(sx(36));
        catList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        catList.setSelector(focusSelector());
        catList.setDrawSelectorOnTop(true);
        catList.setAdapter(cleanRowAdapter(catItems));
        catList.setOnItemClickListener((p, v, pos, id) -> {
            cleanFocusIndex = pos;
            Item it = catItems.get(pos);
            if (it.action != null) it.action.run();
        });
        catList.setOnItemLongClickListener((p, v, pos, id) -> {
            Item it = catItems.get(pos);
            if (it.longAction != null) { it.longAction.run(); return true; }
            return false;
        });
        panel.addView(catList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(360)));
        View line2 = new View(this);
        line2.setBackgroundColor(0xFFACB8F3);
        LinearLayout.LayoutParams line2Lp = new LinearLayout.LayoutParams(
                sx(630), Math.max(1, sx(1)));
        line2Lp.leftMargin = sx(36);
        line2Lp.topMargin = sx(20);
        panel.addView(line2, line2Lp);
        LinearLayout selectRow = new LinearLayout(this);
        selectRow.setOrientation(LinearLayout.HORIZONTAL);
        selectRow.setPadding(sx(32), 0, sx(84), 0);
        TextView selTitle = stext("已选中" + selCount + "项", 36, Color.WHITE);
        selectRow.addView(selTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView selSizeTv = stext(Util.fmtSize(selSize), 36, Color.WHITE);
        selectRow.addView(selSizeTv);
        panel.addView(selectRow);
        TextView totalTv = stext("累计清理 " + Util.fmtSize(prefs.getLong("cleaned_total", 0)), 30, SUB);
        panel.addView(totalTv);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(sx(746),
                sx(600), Gravity.RIGHT | Gravity.TOP);
        panelLp.rightMargin = sx(195);
        panelLp.topMargin = sx(86); // marginTop206 from screen top
        root.addView(panel, panelLp);
        // Bottom center button
        FrameLayout btn = tile(cleanEntries.isEmpty() ? 0x4CFFFFFF : 0xFF2DD185, 300, 100, () -> {
            if (selCount == 0) { toast(cleanEntries.isEmpty() ? "很干净" : "未选择任何项目"); return; }
            confirmDialog("一键清理", "清理选中的 " + selCount + " 项，释放 " + Util.fmtSize(selSize) + "？", () -> {
                runAsync("正在清理", cancelled -> {
                    long freed = 0;
                    List<CleanEntry> remain = new ArrayList<>();
                    for (CleanEntry e : cleanEntries) {
                        if (e.checked && Util.deleteRecursive(e.file)) freed += e.size;
                        else if (e.file.exists()) remain.add(e);
                    }
                    cleanEntries = remain;
                    return freed;
                }, freed -> {
                    prefs.edit().putLong("cleaned_total",
                            prefs.getLong("cleaned_total", 0) + freed).apply();
                    infoDialog("清理完成", "已清理 " + Util.fmtSize(freed)
                            + "\n累计清理 " + Util.fmtSize(prefs.getLong("cleaned_total", 0)));
                    renderClean();
                });
            });
        });
        TextView btnTv = stext(cleanEntries.isEmpty() ? "完成" : "一键清理", 36, Color.WHITE);
        btnTv.setGravity(Gravity.CENTER);
        btn.addView(btnTv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams btnLp = new FrameLayout.LayoutParams(sx(300), sx(100),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        btnLp.bottomMargin = sx(62);
        root.addView(btn, btnLp);
        setCustomScreen("clean", "清理", "", root);
        catList.setSelection(Math.max(0, Math.min(cleanFocusIndex,
                Math.max(0, catItems.size() - 1))));
        catList.requestFocus();
    }

    BaseAdapter cleanRowAdapter(List<Item> rows) {
        // clean_task_item / clean_detail_item: height60 padding16, title32 white,
        // count/size32 #96C8FF, detail/check 32 at right
        return new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int i) { return rows.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                Item it = rows.get(pos);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(sx(16), 0, sx(16), 0);
                row.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, sx(60)));
                TextView title = stext(it.title, 32, Color.WHITE);
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(title, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView size = stext(it.subtitle, 32, SUB);
                size.setSingleLine(true);
                row.addView(size);
                TextView mark = stext(it.checked != null ? (it.checked ? "✓" : "○") : "›",
                        32, SUB);
                mark.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(sx(32), sx(32));
                markLp.leftMargin = sx(16);
                row.addView(mark, markLp);
                return row;
            }
        };
    }

    void showCleanDetail(String category, boolean push) {
        List<Item> list = new ArrayList<>();
        long catSize = 0;
        for (CleanEntry e : cleanEntries) {
            if (!e.category.equals(category)) continue;
            catSize += e.size;
            Item it = new Item(e.file.getName(), Util.fmtSize(e.size), null, () -> {
                e.checked = !e.checked;
            });
            it.tag = e;
            it.file = e.file;
            it.checked = e.checked;
            it.longAction = () -> showProperties(e.file);
            list.add(it);
        }
        final long totalCatSize = catSize;
        Runnable render = () -> {
            // clean_detail: panel 786 wide right155 top236, header90, list360 divider16,
            // path28 #7695DE height160; circle remains at left228 top200
            FrameLayout root = new FrameLayout(this);
            FrameLayout circleWrap = new FrameLayout(this);
            circleWrap.addView(new RingView(this, 0),
                    new FrameLayout.LayoutParams(sx(584), sx(584)));
            TextView state = stext("扫描完成", 78, Color.WHITE);
            state.setGravity(Gravity.CENTER);
            circleWrap.addView(state, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams circleLp = new FrameLayout.LayoutParams(sx(584), sx(584),
                    Gravity.LEFT | Gravity.TOP);
            circleLp.leftMargin = sx(228);
            circleLp.topMargin = sx(80);
            root.addView(circleWrap, circleLp);

            LinearLayout panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(sx(32), 0, sx(32), 0);
            TextView back = stext("‹", 32, Color.WHITE);
            back.setGravity(Gravity.CENTER);
            head.addView(back, new LinearLayout.LayoutParams(sx(33), sx(32)));
            TextView title = stext(category, 32, Color.WHITE);
            LinearLayout.LayoutParams titleLp = wrapLp();
            titleLp.leftMargin = sx(47);
            head.addView(title, titleLp);
            TextView count = stext("(" + list.size() + ")", 32, SUB);
            LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            countLp.leftMargin = sx(8);
            head.addView(count, countLp);
            head.addView(stext(Util.fmtSize(totalCatSize), 32, SUB));
            panel.addView(head, new LinearLayout.LayoutParams(sx(734), sx(90)));
            View line = new View(this);
            line.setBackgroundColor(0xFFACB8F3);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    sx(674), Math.max(1, sx(1)));
            lineLp.leftMargin = sx(32);
            panel.addView(line, lineLp);
            ListView detailList = new ListView(this);
            detailList.setDividerHeight(sx(16));
            detailList.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            detailList.setSelector(focusSelector());
            detailList.setDrawSelectorOnTop(true);
            detailList.setAdapter(cleanRowAdapter(list));
            TextView pathTv = stext("", 28, 0xFF7695DE);
            detailList.setOnItemClickListener((p, v, pos, id) -> {
                cleanDetailFocusIndex = pos;
                Item it = list.get(pos);
                if (it.action != null) it.action.run();
                if (it.tag instanceof CleanEntry) {
                    it.checked = ((CleanEntry) it.tag).checked;
                    ((BaseAdapter) detailList.getAdapter()).notifyDataSetChanged();
                    detailList.post(() -> detailList.setSelection(pos));
                }
            });
            detailList.setOnItemLongClickListener((p, v, pos, id) -> {
                Item it = list.get(pos);
                if (it.longAction != null) { it.longAction.run(); return true; }
                return false;
            });
            detailList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                    if (pos < list.size() && list.get(pos).file != null) {
                        pathTv.setText(list.get(pos).file.getAbsolutePath());
                    }
                }
                @Override public void onNothingSelected(AdapterView<?> p) {}
            });
            LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(360));
            listLp.topMargin = sx(16);
            panel.addView(detailList, listLp);
            View line2 = new View(this);
            line2.setBackgroundColor(0xFFACB8F3);
            LinearLayout.LayoutParams line2Lp = new LinearLayout.LayoutParams(
                    sx(674), Math.max(1, sx(1)));
            line2Lp.leftMargin = sx(32);
            line2Lp.topMargin = sx(20);
            panel.addView(line2, line2Lp);
            LinearLayout.LayoutParams pathLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, sx(160));
            pathLp.leftMargin = sx(32);
            pathLp.topMargin = sx(20);
            panel.addView(pathTv, pathLp);
            FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(sx(786),
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.RIGHT | Gravity.TOP);
            panelLp.rightMargin = sx(155);
            panelLp.topMargin = sx(116); // marginTop236 from screen top
            root.addView(panel, panelLp);
            setCustomScreen("clean_detail", category, "", root);
            detailList.setSelection(Math.max(0, Math.min(cleanDetailFocusIndex,
                    Math.max(0, list.size() - 1))));
            detailList.requestFocus();
        };
        if (push) go(render); else replace(render);
    }

    String memoryInfo() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return "";
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return "可用内存 " + Util.fmtSize(mi.availMem) + " / 总内存 " + Util.fmtSize(mi.totalMem);
    }

    List<CleanEntry> scanClean(AtomicBoolean cancelled) {
        List<CleanEntry> out = new ArrayList<>();
        // Own cache
        addClean(out, getCacheDir(), "系统缓存", true);
        File extCache = getExternalCacheDir();
        if (extCache != null) addClean(out, extCache, "系统缓存", true);
        Set<String> installed = new HashSet<>();
        for (PackageInfo pi : getPackageManager().getInstalledPackages(0)) installed.add(pi.packageName);
        scanCleanRecursive(Util.externalRoot(), out, cancelled, 0, new int[]{0}, installed);
        out.sort((a, b) -> Long.compare(b.size, a.size));
        if (out.size() > 500) out = new ArrayList<>(out.subList(0, 500));
        return out;
    }

    void addClean(List<CleanEntry> out, File f, String category, boolean checked) {
        if (f == null || !f.exists()) return;
        long size = f.isDirectory() ? Util.dirSize(f) : f.length();
        if (size <= 0 && !f.isDirectory()) return;
        for (CleanEntry e : out) if (e.file.equals(f)) return;
        out.add(new CleanEntry(f, category, size, checked));
    }

    void scanCleanRecursive(File dir, List<CleanEntry> out, AtomicBoolean cancelled,
                            int depth, int[] visited, Set<String> installed) {
        if (cancelled.get() || depth > 6 || visited[0] > 60000) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (cancelled.get()) return;
            visited[0]++;
            String name = k.getName();
            String lower = name.toLowerCase(Locale.US);
            if (k.isDirectory()) {
                // Residual data of uninstalled apps: Android/data/<package>
                if (depth == 2 && dir.getName().equals("data")
                        && dir.getParentFile() != null && dir.getParentFile().getName().equals("Android")
                        && name.contains(".") && !installed.contains(name)) {
                    addClean(out, k, "软件卸载残余", true);
                    continue;
                }
                if (lower.equals("cache") || lower.equals(".thumbnails") || lower.equals("logs")
                        || lower.equals("log") || lower.equals("temp") || lower.equals("tmp")) {
                    // Only offer cache dirs under Android/data/<pkg>/ or shallow folders
                    if (depth >= 2) { addClean(out, k, "软件缓存", true); continue; }
                }
                File[] sub = k.listFiles();
                if (sub != null && sub.length == 0 && depth >= 1 && !name.startsWith(".")) {
                    addClean(out, k, "空文件夹", true);
                    continue;
                }
                if (!name.startsWith(".") || lower.equals(".thumbnails")) {
                    scanCleanRecursive(k, out, cancelled, depth + 1, visited, installed);
                }
            } else {
                if (lower.endsWith(".log") || lower.endsWith(".tmp") || lower.endsWith(".cache")) {
                    addClean(out, k, "广告日志/临时文件", true);
                } else if (Util.isApk(k)) {
                    PackageInfo pi = getPackageManager().getPackageArchiveInfo(k.getAbsolutePath(), 0);
                    boolean isInstalled = pi != null && installed.contains(pi.packageName);
                    addClean(out, k, isInstalled ? "残余APK（已安装）" : "无用APK（未安装）", isInstalled);
                } else if (k.length() > 200L * 1024 * 1024) {
                    addClean(out, k, "大文件", false);
                }
            }
        }
    }

    // ------------------------------------------------------------ apps / uninstall / essential
    void showApps(boolean includeSystem) {
        runAsync("正在读取应用列表", cancelled -> {
            PackageManager pm = getPackageManager();
            List<PackageInfo> packages = pm.getInstalledPackages(0);
            List<PackageInfo> filtered = new ArrayList<>();
            for (PackageInfo pi : packages) {
                boolean system = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean updatedSystem = (pi.applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (!includeSystem && system && !updatedSystem) continue;
                if (pi.packageName.equals(getPackageName())) continue;
                filtered.add(pi);
            }
            filtered.sort((a, b) -> String.valueOf(a.applicationInfo.loadLabel(pm))
                    .compareToIgnoreCase(String.valueOf(b.applicationInfo.loadLabel(pm))));
            return filtered;
        }, packages -> {
            PackageManager pm = getPackageManager();
            List<Item> list = new ArrayList<>();
            list.add(new Item(includeSystem ? "只显示用户应用" : "显示全部应用（含系统）",
                    packages.size() + " 个应用", "🔀", () -> replace(() -> showApps(!includeSystem))));
            for (PackageInfo pi : packages) {
                String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
                long size = 0;
                try { size = new File(pi.applicationInfo.sourceDir).length(); } catch (Exception ignored) {}
                Item it = new Item(label, pi.packageName + " · " + pi.versionName + " · " + Util.fmtSize(size),
                        "📱", () -> appMenu(pi));
                try { it.drawable = pi.applicationInfo.loadIcon(pm); } catch (Exception ignored) {}
                it.longAction = () -> appMenu(pi);
                list.add(it);
            }
            gridColumns = 6;
            setScreen("apps", "软件卸载", "", list, true);
        });
    }

    void appMenu(PackageInfo pi) {
        PackageManager pm = getPackageManager();
        String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
        String[] options = {"打开", "卸载", "应用信息 / 清除缓存", "详情"};
        new AlertDialog.Builder(this).setTitle(label).setItems(options, (d, w) -> {
            if (w == 0) {
                Intent launch = pm.getLaunchIntentForPackage(pi.packageName);
                if (launch != null) startActivity(launch);
                else toast("此应用没有可启动的界面");
            } else if (w == 1) {
                try {
                    startActivity(new Intent(Intent.ACTION_DELETE,
                            Uri.parse("package:" + pi.packageName)));
                } catch (Exception e) { toast("无法卸载：" + e.getMessage()); }
            } else if (w == 2) {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + pi.packageName)));
                } catch (Exception e) { toast("无法打开应用信息"); }
            } else {
                long size = 0;
                try { size = new File(pi.applicationInfo.sourceDir).length(); } catch (Exception ignored) {}
                infoDialog(label, "包名：" + pi.packageName
                        + "\n版本：" + pi.versionName + " (" + pi.versionCode + ")"
                        + "\n安装包大小：" + Util.fmtSize(size)
                        + "\n安装时间：" + Util.fmtDate(pi.firstInstallTime)
                        + "\n更新时间：" + Util.fmtDate(pi.lastUpdateTime)
                        + "\n路径：" + pi.applicationInfo.sourceDir);
            }
        }).show();
    }

    void showEssential() {
        // activity_essential: feedback btn top350 right100 h80 bg#37A7F8;
        // horizontal cards 240x386 marginRight30, poster338, name32 h40, icon130 top80
        FrameLayout root = new FrameLayout(this);
        LinearLayout feedback = new LinearLayout(this);
        feedback.setOrientation(LinearLayout.HORIZONTAL);
        feedback.setGravity(Gravity.CENTER_VERTICAL);
        feedback.setBackground(tileBg(0xFF37A7F8));
        addHover(feedback);
        ImageView fbIcon = iconView("menu_info", 40);
        LinearLayout.LayoutParams fbIconLp = new LinearLayout.LayoutParams(sx(40), sx(40));
        fbIconLp.leftMargin = sx(34);
        feedback.addView(fbIcon, fbIconLp);
        TextView fbTv = stext("反馈", 36, Color.WHITE);
        LinearLayout.LayoutParams fbTvLp = wrapLp();
        fbTvLp.leftMargin = sx(20);
        fbTvLp.rightMargin = sx(34);
        feedback.addView(fbTv, fbTvLp);
        feedback.setOnClickListener(v -> go(this::showFeedback));
        FrameLayout.LayoutParams fbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, sx(80), Gravity.RIGHT | Gravity.TOP);
        fbLp.rightMargin = sx(100);
        fbLp.topMargin = sx(230); // marginTop350 from screen top
        root.addView(feedback, fbLp);

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(sx(60), 0, sx(60), 0);
        PackageManager pm = getPackageManager();
        java.util.List<Object[]> cards = new ArrayList<>();
        cards.add(new Object[]{"说明", "原版云端推荐已停运，本版本为本地常用入口", null, null});
        Object[][] caps = {
                {"浏览器", new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))},
                {"视频播放器", new Intent(Intent.ACTION_VIEW).setType("video/*")},
                {"音乐播放器", new Intent(Intent.ACTION_VIEW).setType("audio/*")},
                {"图片查看器", new Intent(Intent.ACTION_VIEW).setType("image/*")},
                {"系统设置", new Intent(Settings.ACTION_SETTINGS)},
                {"Wi-Fi 设置", new Intent(Settings.ACTION_WIFI_SETTINGS)},
        };
        for (Object[] cap : caps) {
            Intent intent = (Intent) cap[1];
            java.util.List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
            String sub = resolved.isEmpty() ? "未安装" : resolved.get(0).loadLabel(pm).toString();
            final String pkg = resolved.isEmpty() ? null : resolved.get(0).activityInfo.packageName;
            Drawable icon = null;
            try { if (!resolved.isEmpty()) icon = resolved.get(0).loadIcon(pm); } catch (Exception ignored) {}
            cards.add(new Object[]{cap[0], sub, icon, (Runnable) () -> {
                try {
                    Intent launch = pkg != null ? pm.getLaunchIntentForPackage(pkg) : null;
                    startActivity(launch != null ? launch : intent);
                } catch (Exception e) { toast("无法打开"); }
            }});
        }
        cards.add(new Object[]{"本地安装包", "从本地 APK 安装软件", null,
                (Runnable) () -> go(() -> showCategory("apk"))});
        cards.add(new Object[]{"已安装应用管理", "打开、卸载、查看详情", null,
                (Runnable) () -> go(() -> showApps(true))});
        java.util.List<PackageInfo> userApps = new ArrayList<>();
        for (PackageInfo pi : pm.getInstalledPackages(0)) {
            boolean system = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (!system && !pi.packageName.equals(getPackageName())) userApps.add(pi);
        }
        userApps.sort((a, b) -> Long.compare(b.lastUpdateTime, a.lastUpdateTime));
        int count = 0;
        for (PackageInfo pi : userApps) {
            if (count++ >= 30) break;
            String label = String.valueOf(pi.applicationInfo.loadLabel(pm));
            Drawable icon = null;
            try { icon = pi.applicationInfo.loadIcon(pm); } catch (Exception ignored) {}
            cards.add(new Object[]{label, pi.packageName + " · " + pi.versionName, icon,
                    (Runnable) () -> appMenu(pi)});
        }
        View firstCard = null;
        for (Object[] card : cards) {
            FrameLayout t = tile(0x3324ABFF, 240, 386, () -> {
                if (card[3] != null) ((Runnable) card[3]).run();
                else infoDialog((String) card[0], (String) card[1]);
            });
            ImageView iv = new ImageView(this);
            if (card[2] != null) iv.setImageDrawable((Drawable) card[2]);
            else iv.setImageResource(resId("main_essential"));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(sx(130), sx(130),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            ivLp.topMargin = sx(80);
            t.addView(iv, ivLp);
            TextView sub = stext((String) card[1], 24, SUB);
            sub.setGravity(Gravity.CENTER);
            sub.setMaxLines(2);
            FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            subLp.topMargin = sx(240);
            subLp.leftMargin = sx(16); subLp.rightMargin = sx(16);
            t.addView(sub, subLp);
            TextView name = stext((String) card[0], 32, Color.WHITE);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
            name.setMarqueeRepeatLimit(-1);
            name.setSelected(true);
            FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sx(40),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            t.addView(name, nameLp);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(sx(240), sx(386));
            tLp.rightMargin = sx(30);
            row.addView(t, tLp);
            if (firstCard == null) firstCard = t;
        }
        scroll.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        scrollLp.bottomMargin = sx(50);
        root.addView(scroll, scrollLp);
        setCustomScreen("essential", "必备软件", "", root);
        if (firstCard != null) firstCard.requestFocus();
    }

    // ------------------------------------------------------------ settings / more
    Item toggleItem(String title, String desc, String icon, String key, boolean def) {
        boolean on = prefs.getBoolean(key, def);
        return new Item(title, desc + " · " + (on ? "开" : "关"), icon, () -> {
            prefs.edit().putBoolean(key, !on).apply();
            refresh();
        });
    }

    View settingRow(String title, String details, String value, boolean valueOn, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(sx(38), 0, sx(38), 0);
        row.setBackground(tileBg(Color.TRANSPARENT));
        addHover(row);
        row.setOnClickListener(v -> action.run());
        TextView titleTv = stext(title, 36, Color.WHITE);
        row.addView(titleTv);
        TextView detailsTv = stext(details, 30, SUB);
        detailsTv.setSingleLine(true);
        detailsTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        detLp.leftMargin = sx(24);
        row.addView(detailsTv, detLp);
        if (value != null) {
            if (!title.equals("显示方式")) { // first row has no "|" in original
                TextView sep = stext("|", 30, Color.WHITE);
                row.addView(sep);
            }
            TextView valueTv = stext(value, 30, valueOn ? 0xFF59F9B0 : Color.WHITE);
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            valLp.leftMargin = sx(40);
            row.addView(valueTv, valLp);
        }
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sx(106)));
        return row;
    }
    View settingDivider() {
        View v = new View(this);
        v.setBackgroundColor(0xFF7A85F1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sx(1320), Math.max(1, sx(1)));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = sx(25);
        lp.bottomMargin = sx(25);
        v.setLayoutParams(lp);
        return v;
    }
    Runnable togglePref(String key, boolean def) {
        return () -> {
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            refresh();
        };
    }
    String onOff(String key, boolean def) { return prefs.getBoolean(key, def) ? "开" : "关"; }

    void showSettings() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        // activity_setting: content width1396 margins150, scroll marginTop160 bottom50
        col.setPadding(sx(262), sx(40), sx(262), sx(50));
        boolean grid = prefs.getString("view_mode", "grid").equals("grid");
        col.addView(settingRow("显示方式", "当前文件内容显示的方式为", grid ? "网格视图" : "列表视图", true,
                this::toggleViewMode));
        col.addView(settingDivider());
        col.addView(settingRow("自动清理安装包", "安装后, 自动删除软件安装包",
                onOff("auto_delete_apk", false), prefs.getBoolean("auto_delete_apk", false),
                togglePref("auto_delete_apk", false)));
        col.addView(settingDivider());
        col.addView(settingRow("图片设置", "不显示低于100K的图片",
                onOff("hide_small_image", false), prefs.getBoolean("hide_small_image", false),
                togglePref("hide_small_image", false)));
        col.addView(settingDivider());
        col.addView(settingRow("快速打开", "识别新增移动设备, 提供打开菜单",
                onOff("usb_quick_open", true), prefs.getBoolean("usb_quick_open", true),
                togglePref("usb_quick_open", true)));
        col.addView(settingDivider());
        col.addView(settingRow("关联推荐", "安装和视频内容较少时, 显示推荐内容",
                onOff("show_recommend", true), prefs.getBoolean("show_recommend", true),
                togglePref("show_recommend", true)));
        col.addView(settingDivider());
        col.addView(settingRow("视频分类", "扫描“家庭网络”中的视频文件",
                onOff("scan_smb_video", true), prefs.getBoolean("scan_smb_video", true),
                togglePref("scan_smb_video", true)));
        col.addView(settingDivider());
        col.addView(settingRow("隐藏文件", "显示隐藏文件",
                onOff("show_hidden", false), prefs.getBoolean("show_hidden", false),
                togglePref("show_hidden", false)));
        col.addView(settingDivider());
        col.addView(settingRow("默认下载地址",
                "下载文件时, 默认保存地址：" + Util.downloadDir(this).getAbsolutePath(), null, false, () -> {
            pickFolderPurpose = "download_dir";
            toast("请选择文件夹，然后按菜单键选择当前文件夹");
            go(() -> showDir(Util.externalRoot()));
        }));
        col.addView(settingDivider());
        col.addView(settingRow("清除关联", "点击清除默认关联打开方式", null, false, () -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) { toast("无法打开"); }
        }));
        col.addView(settingDivider());
        col.addView(settingRow("排序方式", "文件排序", prefs.getString("sort_mode", "name").equals("date") ? "日期排序" : "名称排序", true, () -> {
            boolean date = prefs.getString("sort_mode", "name").equals("date");
            prefs.edit().putString("sort_mode", date ? "name" : "date").apply();
            refresh();
        }));
        col.addView(settingDivider());
        col.addView(settingRow("自动播放下一集", "视频播放完成后自动下一集",
                onOff("auto_next_video", true), prefs.getBoolean("auto_next_video", true),
                togglePref("auto_next_video", true)));
        col.addView(settingDivider());
        col.addView(settingRow("开机自动启动服务", "开机恢复快速传输/共享磁盘",
                onOff("auto_start_servers", false), prefs.getBoolean("auto_start_servers", false),
                togglePref("auto_start_servers", false)));
        int rowIndex = 0;
        View restore = null;
        for (int i = 0; i < col.getChildCount(); i++) {
            View child = col.getChildAt(i);
            if (!child.isFocusable()) continue;
            final int idx = rowIndex++;
            child.setOnFocusChangeListener((view, has) -> {
                float target = has ? 1.02f : 1f;
                view.animate().scaleX(target).scaleY(target).setDuration(200).start();
                if (has) settingsFocusIndex = idx;
            });
            if (idx == settingsFocusIndex) restore = child;
        }
        scroll.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setCustomScreen("settings", "设置", "", scroll);
        if (restore != null) restore.requestFocus();
        else if (col.getChildCount() > 0) col.getChildAt(0).requestFocus();
    }

    FrameLayout moreTile(int color, String icon, String label, Runnable action) {
        // activity_more: 300x300, icon100 marginTop90, label36 marginBottom16
        FrameLayout t = tile(color, 300, 300, action);
        ImageView iv = iconView(icon, 100);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(sx(100), sx(100),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        ivLp.topMargin = sx(90);
        t.addView(iv, ivLp);
        TextView tv = stext(label, 36, Color.WHITE);
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tvLp.bottomMargin = sx(16);
        t.addView(tv, tvLp);
        return t;
    }

    void showMore() {
        FrameLayout root = new FrameLayout(this);
        LinearLayout tiles = new LinearLayout(this);
        tiles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout setting = moreTile(0xFF23C1DD, "more_set", "设置", () -> go(this::showSettings));
        row1.addView(setting);
        FrameLayout update = moreTile(0xFF1CCC7C, "more_upd", "更新", () ->
                infoDialog("检查更新", "当前版本 v3.3.6\n已是最新版本。"));
        LinearLayout.LayoutParams updLp = (LinearLayout.LayoutParams) update.getLayoutParams();
        updLp.leftMargin = sx(8);
        update.setLayoutParams(updLp);
        row1.addView(update);
        tiles.addView(row1);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout down = moreTile(0xFFA763FF, "more_down", "下载管理", () -> go(this::showDownloads));
        row2.addView(down);
        FrameLayout essential = moreTile(0xFFFEB446, "more_ess", "必备软件", () -> go(this::showEssential));
        LinearLayout.LayoutParams essLp = (LinearLayout.LayoutParams) essential.getLayoutParams();
        essLp.leftMargin = sx(8);
        essential.setLayoutParams(essLp);
        row2.addView(essential);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = sx(8);
        tiles.addView(row2, row2Lp);
        FrameLayout.LayoutParams tilesLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.LEFT | Gravity.TOP);
        tilesLp.leftMargin = sx(160);
        tilesLp.topMargin = sx(124); // marginTop244 from screen top
        root.addView(tiles, tilesLp);
        // feedback_left: marginTop166 right160, texts32, QR300
        LinearLayout contact = new LinearLayout(this);
        contact.setOrientation(LinearLayout.VERTICAL);
        TextView contactTitle = stext("联系我们", 32, Color.WHITE);
        contactTitle.setGravity(Gravity.CENTER_HORIZONTAL);
        contact.addView(contactTitle);
        TextView reason = stext("吐槽或者有任何意见都可以通过以下方式\n联系我们:)", 32, 0xFF7CAFFE);
        LinearLayout.LayoutParams reasonLp = wrapLp();
        reasonLp.topMargin = sx(30);
        contact.addView(reason, reasonLp);
        String[][] rows = {{"QQ群", "149038489"}, {"新浪微博", "@小白文件管理器"},
                {"论 坛", "bbs.xiaobaifile.com"}};
        for (int i = 0; i < rows.length; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(stext(rows[i][0], 32, 0xFF7CAFFE));
            TextView val = stext(rows[i][1], 32, Color.WHITE);
            LinearLayout.LayoutParams valLp = wrapLp();
            valLp.leftMargin = sx(58);
            row.addView(val, valLp);
            LinearLayout.LayoutParams rowLp = wrapLp();
            rowLp.topMargin = sx(i == 0 ? 30 : 20);
            if (i == 1) rowLp.bottomMargin = sx(20);
            contact.addView(row, rowLp);
        }
        LinearLayout qrRow = new LinearLayout(this);
        qrRow.setOrientation(LinearLayout.HORIZONTAL);
        qrRow.setGravity(Gravity.BOTTOM);
        LinearLayout weixin = new LinearLayout(this);
        weixin.setOrientation(LinearLayout.VERTICAL);
        weixin.addView(stext("微信号：xiaobaifile", 32, Color.WHITE));
        weixin.addView(stext("扫一扫微信关注", 32, Color.WHITE));
        LinearLayout.LayoutParams weixinLp = wrapLp();
        weixinLp.rightMargin = sx(86);
        qrRow.addView(weixin, weixinLp);
        Bitmap qr = Util.qr("xiaobaifile", 600);
        if (qr != null) {
            ImageView qrIv = new ImageView(this);
            qrIv.setImageBitmap(qr);
            qrIv.setBackgroundColor(Color.WHITE);
            qrIv.setPadding(sx(12), sx(12), sx(12), sx(12));
            qrRow.addView(qrIv, new LinearLayout.LayoutParams(sx(300), sx(300)));
        }
        LinearLayout.LayoutParams qrRowLp = wrapLp();
        qrRowLp.topMargin = sx(30);
        contact.addView(qrRow, qrRowLp);
        // Extra local entries kept below the original contact panel
        String[][] links = {{"意见反馈", "feedback"}, {"遥控器", "remote"},
                {"远程下载教程", "guide_download"}, {"视频播放教程", "guide_video"},
                {"多屏互动教程", "guide_multi"}, {"关于", "about"}};
        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String[] link : links) {
            TextView tv = stext(link[0], 28, Color.WHITE);
            tv.setBackground(tileBg(Color.TRANSPARENT));
            addHover(tv);
            tv.setPadding(sx(12), sx(8), sx(12), sx(8));
            tv.setOnClickListener(v -> {
                switch (link[1]) {
                    case "feedback": go(this::showFeedback); break;
                    case "remote": go(this::showRemote); break;
                    case "guide_download": go(() -> showGuide("download")); break;
                    case "guide_video": go(() -> showGuide("video")); break;
                    case "guide_multi": go(() -> showGuide("multiscreen")); break;
                    default: showAbout(); break;
                }
            });
            linkRow.addView(tv);
        }
        LinearLayout.LayoutParams linkRowLp = wrapLp();
        linkRowLp.topMargin = sx(24);
        contact.addView(linkRow, linkRowLp);
        FrameLayout.LayoutParams contactLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.RIGHT | Gravity.TOP);
        contactLp.rightMargin = sx(160);
        contactLp.topMargin = sx(46); // marginTop166 from screen top
        root.addView(contact, contactLp);
        setCustomScreen("more", "更多", "", root);
        setting.requestFocus();
    }

    String storageInfo() {
        StringBuilder sb = new StringBuilder();
        for (File v : Util.volumes(this)) {
            try {
                StatFs sf = new StatFs(v.getAbsolutePath());
                sb.append(v.getAbsolutePath()).append("：可用 ")
                        .append(Util.fmtSize(sf.getAvailableBytes()))
                        .append(" / 总共 ").append(Util.fmtSize(sf.getTotalBytes())).append("\n");
            } catch (Exception ignored) {}
        }
        return sb.toString().trim();
    }

    void showAbout() {
        infoDialog("关于小白文件管理器",
                "版本：v3.3.6\n"
                + "支持：Android 9（API 28）及以上，含 Android TV\n\n"
                + "本应用为根据原 APK 功能清单进行的干净重写："
                + "未复制原应用代码、图片与品牌资源，未包含原广告/推送/统计 SDK。\n\n"
                + "依赖开源库：jCIFS-NG（SMB，LGPL）、ZXing（二维码，Apache-2.0）、"
                + "Bouncy Castle、SLF4J。");
    }

    void showGuide(String which) {
        String title;
        String[][] steps;
        if (which.equals("download")) {
            title = "小白远程下载教程";
            steps = new String[][]{
                    {"1、访问页面", "在电脑浏览器访问电视上显示的远程下载地址"},
                    {"2、选择关联设备", "保持电脑与电视处于同一网络, 与电视/盒子建立连接"},
                    {"3、新建下载", "将文件地址提交到输入框, 或直接选择本地的BT文件来在电视/盒子中建立下载任务"},
                    {"4、手机访问下载", "除了电脑之外, 还可以使用手机进行操作, 扫描二维码打开远程下载管理页面按照电脑上步骤操作即可"}};
        } else if (which.equals("video")) {
            title = "视频播放教程";
            steps = new String[][]{
                    {"播放", "点击视频文件即可播放，支持断点续播"},
                    {"字幕", "同文件夹下同名 .srt 字幕会自动匹配，也可在菜单中选择"},
                    {"控制", "遥控器左右键快退/快进，菜单键打开解码/字幕设置"},
                    {"兼容", "格式不受支持时，可选择“其他播放器”打开"}};
        } else {
            title = "多屏互动教程";
            steps = new String[][]{
                    {"扫码连接", "手机与电视连接同一网络，扫描二维码"},
                    {"推送内容", "在网页中上传文件、提交下载链接或推送文字"},
                    {"电视接收", "内容将立即出现在电视上"}};
        }
        // layout_download_guide_item: title40 top30, heading36 left170 top100,
        // desc30 left/right170 top166; weixin guide columns 386 wide
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView titleTv = stext(title, 40, Color.WHITE);
        titleTv.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = sx(30);
        root.addView(titleTv, titleLp);
        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setGravity(Gravity.CENTER_HORIZONTAL);
        for (int i = 0; i < steps.length; i++) {
            if (i > 0) {
                TextView arrow = stext("›", 55, 0xFF96C8FF);
                arrow.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(sx(160), sx(55));
                arrowLp.topMargin = sx(330);
                cols.addView(arrow, arrowLp);
            }
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView head = stext(steps[i][0], 36, Color.WHITE);
            head.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            headLp.bottomMargin = sx(36);
            col.addView(head, headLp);
            FrameLayout pic = new FrameLayout(this);
            GradientDrawable picBg = new GradientDrawable();
            picBg.setColor(0x3324ABFF);
            pic.setBackground(picBg);
            TextView num = stext(String.valueOf(i + 1), 120, Color.WHITE);
            num.setGravity(Gravity.CENTER);
            pic.addView(num, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            col.addView(pic, new LinearLayout.LayoutParams(sx(386), sx(406)));
            TextView desc = stext(steps[i][1], 30, Color.WHITE);
            desc.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            descLp.topMargin = sx(36);
            col.addView(desc, descLp);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(sx(386),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            colLp.topMargin = sx(90);
            cols.addView(col, colLp);
        }
        root.addView(cols);
        setCustomScreen("guide", title, "", root);
    }

    FrameLayout feedbackCard(int color, String icon, String label, Runnable action) {
        // activity_feedback card: 700x256, icon204 marginLeft60 top32, text40 left320 top108
        FrameLayout t = tile(color, 700, 256, action);
        ImageView iv = iconView(icon, 204);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(sx(204), sx(204),
                Gravity.LEFT | Gravity.TOP);
        ivLp.leftMargin = sx(60);
        ivLp.topMargin = sx(32);
        t.addView(iv, ivLp);
        TextView tv = stext(label, 40, Color.WHITE);
        FrameLayout.LayoutParams tvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.LEFT | Gravity.TOP);
        tvLp.leftMargin = sx(320);
        tvLp.topMargin = sx(108);
        t.addView(tv, tvLp);
        return t;
    }

    void showFeedback() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setPadding(sx(130), sx(40), 0, 0); // cards marginTop160 from screen top
        FrameLayout unnecessary = feedbackCard(0xFFF87037, "menu_cancel", "没有我要的软件",
                () -> saveFeedback("没有我要的软件"));
        cards.addView(unnecessary);
        FrameLayout tooLittle = feedbackCard(0xFFFFC04E, "main_essential", "推荐的软件太少了",
                () -> saveFeedback("推荐的软件太少了"));
        LinearLayout.LayoutParams tlLp = (LinearLayout.LayoutParams) tooLittle.getLayoutParams();
        tlLp.leftMargin = sx(176);
        tooLittle.setLayoutParams(tlLp);
        cards.addView(tooLittle);
        root.addView(cards);
        TextView tips = stext("还可以通过以下两种途径反馈：", 36, 0xFF97C7FE);
        LinearLayout.LayoutParams tipsLp = wrapLp();
        tipsLp.topMargin = sx(140); // tips marginTop556 from screen top
        tipsLp.leftMargin = sx(140);
        root.addView(tips, tipsLp);
        LinearLayout ways = new LinearLayout(this);
        ways.setOrientation(LinearLayout.HORIZONTAL);
        String[][] wayDefs = {{"一、加入QQ群", "跟相同遭遇的用户享受\n一起PK工作人员的快感！", "QQ群：149038489"},
                {"二、关注官方微信", "私下反馈问题\n还可以调戏客服MM", "微信公众号：xiaobaifile"}};
        for (int i = 0; i < wayDefs.length; i++) {
            FrameLayout mode = new FrameLayout(this);
            TextView t1 = stext(wayDefs[i][0], 40, Color.WHITE);
            mode.addView(t1);
            TextView t2 = stext(wayDefs[i][1], 30, 0xFF97C7FE);
            t2.setLineSpacing(sx(8), 1f);
            FrameLayout.LayoutParams t2Lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            t2Lp.topMargin = sx(70);
            mode.addView(t2, t2Lp);
            TextView t3 = stext(wayDefs[i][2], 30, 0xFF97C7FE);
            FrameLayout.LayoutParams t3Lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            t3Lp.topMargin = sx(236);
            mode.addView(t3, t3Lp);
            Bitmap qr = Util.qr(wayDefs[i][2], 640);
            if (qr != null) {
                ImageView qrIv = new ImageView(this);
                qrIv.setImageBitmap(qr);
                qrIv.setBackgroundColor(Color.WHITE);
                qrIv.setPadding(sx(10), sx(10), sx(10), sx(10));
                FrameLayout.LayoutParams qrLp = new FrameLayout.LayoutParams(sx(320), sx(320));
                qrLp.leftMargin = sx(380);
                mode.addView(qrIv, qrLp);
            }
            LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(sx(700), sx(320));
            modeLp.leftMargin = sx(i == 0 ? 140 : 198);
            ways.addView(mode, modeLp);
        }
        LinearLayout.LayoutParams waysLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        waysLp.topMargin = sx(54);
        root.addView(ways, waysLp);
        setCustomScreen("feedback", "意见反馈", "", root);
        unnecessary.requestFocus();
    }

    void saveFeedback(String text) {
        if (text == null || text.trim().isEmpty()) return;
        try {
            File f = new File(getExternalFilesDir(null), "feedback.txt");
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write((Util.fmtDate(System.currentTimeMillis()) + " " + text + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
        new AlertDialog.Builder(this).setTitle("感谢反馈")
                .setMessage("你的意见已保存到本地。是否通过邮件发送？")
                .setPositiveButton("发送邮件", (d, w) -> {
                    try {
                        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
                        i.putExtra(Intent.EXTRA_SUBJECT, "小白文件管理器反馈");
                        i.putExtra(Intent.EXTRA_TEXT, text);
                        startActivity(i);
                    } catch (Exception e) { toast("没有可用的邮件应用"); }
                })
                .setNegativeButton("不用了", null).show();
    }

    // ------------------------------------------------------------ keys / back
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (scanOverlay != null && code == KeyEvent.KEYCODE_BACK) {
                if (scanCancel != null) scanCancel.run();
                hideScanning();
                return true;
            }
            if (menuDrawer != null) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                    closeMenu();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { menuFlipPage(1); return true; }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) { menuFlipPage(-1); return true; }
                return super.dispatchKeyEvent(event);
            }
            if (code == KeyEvent.KEYCODE_MENU) {
                contextMenu();
                return true;
            }
            // Multi-select: guarantee D-pad movement even if focus was
            // lost (e.g. menu drawer removal). OK toggles in place.
            if (selecting && (screen.equals("dir") || screen.startsWith("category")
                    || screen.equals("search") || screen.equals("zip"))) {
                AbsListView active = activeListView();
                if (active != null && !items.isEmpty()) {
                    int cols = active == gridView ? Math.max(1, gridColumns) : 1;
                    int delta = 0;
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT) delta = -1;
                    else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) delta = 1;
                    else if (code == KeyEvent.KEYCODE_DPAD_UP) delta = -cols;
                    else if (code == KeyEvent.KEYCODE_DPAD_DOWN) delta = cols;
                    if (delta != 0) {
                        // Grid left/right stay within the row, like GridView
                        if (active == gridView && delta == -1
                                && focusedIndex % cols == 0) return true;
                        if (active == gridView && delta == 1
                                && focusedIndex % cols == cols - 1) return true;
                        int pos = Math.max(0, Math.min(focusedIndex + delta,
                                items.size() - 1));
                        focusedIndex = pos;
                        active.requestFocus();
                        active.setSelection(pos);
                        active.post(() -> {
                            View child = active.getChildAt(
                                    pos - active.getFirstVisiblePosition());
                            if (child != null) applyItemFocusScale(child);
                        });
                        updateBottomInfo();
                        return true;
                    }
                    if ((code == KeyEvent.KEYCODE_DPAD_CENTER
                            || code == KeyEvent.KEYCODE_ENTER)
                            && !active.hasFocus()) {
                        File f = focusedFile();
                        if (f != null) toggleSelectedFile(f);
                        return true;
                    }
                }
            }
            if (screen.equals("downloads")
                    && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                boolean target = code == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (target != downloadsTabCompleted) {
                    downloadsTabCompleted = target;
                    refresh();
                    return true;
                }
            }
            if (screen.equals("video") && videoView != null) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    videoView.seekTo(Math.max(0, videoView.getCurrentPosition() - 10000));
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    videoView.seekTo(videoView.getCurrentPosition() + 10000);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    if (videoView.isPlaying()) videoView.pause(); else videoView.start();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (menuDrawer != null) { closeMenu(); return; }
        if (selecting) {
            selecting = false;
            selected.clear();
            updateCheckedInPlace();
            return;
        }
        if (!backStack.isEmpty()) {
            stopMedia();
            mediaMenuAction = null;
            Runnable prev = backStack.pop();
            currentRender = prev;
            prev.run();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackTime < 2000) {
            super.onBackPressed();
        } else {
            lastBackTime = now;
            toast("再按一次退出程序");
        }
    }
}
