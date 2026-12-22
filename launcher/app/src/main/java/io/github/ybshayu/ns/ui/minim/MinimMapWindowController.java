package io.github.ybshayu.ns.ui.minim;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.ybshayu.ns.data.Prefs;

/** Sends the selected map app the Budi floating-map bounds protocol. */
final class MinimMapWindowController {
    private static final String TAG = "MinimMapWindow";
    private static final long UPDATE_DELAY_MS = 60L;

    private final Context context;
    private final PackageManager packageManager;
    private final Prefs prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FrameLayout placeholder;
    private final TextView selectedMap;
    private final TextView status;

    private String selectedPackage = "";
    private String selectedLabel = "";
    private boolean selectedSupportsDefaultProtocol;
    private boolean attached;
    private boolean enabled;
    private boolean mapShown;
    private ViewTreeObserver attachedObserver;
    private int lastX;
    private int lastY;
    private int lastRight;
    private int lastBottom;
    private String lastPackage;

    private final Runnable syncBounds = new Runnable() {
        public void run() {
            sendBoundsIfNeeded();
        }
    };

    private final Runnable hideAfterDetach = new Runnable() {
        public void run() {
            if (!attached && enabled) {
                enabled = false;
                sendHideBroadcast();
            }
        }
    };

    private final View.OnLayoutChangeListener layoutListener =
            new View.OnLayoutChangeListener() {
                public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                           int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (right > left && bottom > top) scheduleBoundsUpdate();
                }
            };

    private final ViewTreeObserver.OnGlobalLayoutListener globalLayoutListener =
            new ViewTreeObserver.OnGlobalLayoutListener() {
                public void onGlobalLayout() {
                    scheduleBoundsUpdate();
                }
            };

    MinimMapWindowController(Context context, FrameLayout placeholder,
                             TextView selectedMap, TextView status, Prefs prefs) {
        this.context = context;
        this.packageManager = context.getPackageManager();
        this.placeholder = placeholder;
        this.selectedMap = selectedMap;
        this.status = status;
        this.prefs = prefs;
        loadSavedOrDefaultMap();
    }

    void attach() {
        if (attached) return;
        mainHandler.removeCallbacks(hideAfterDetach);
        attached = true;
        placeholder.addOnLayoutChangeListener(layoutListener);
        attachedObserver = placeholder.getViewTreeObserver();
        if (attachedObserver.isAlive()) {
            attachedObserver.addOnGlobalLayoutListener(globalLayoutListener);
        }
        scheduleBoundsUpdate();
    }

    void detach() {
        if (!attached) return;
        placeholder.removeCallbacks(syncBounds);
        placeholder.removeOnLayoutChangeListener(layoutListener);
        if (attachedObserver != null && attachedObserver.isAlive()) {
            attachedObserver.removeOnGlobalLayoutListener(globalLayoutListener);
        }
        attachedObserver = null;
        attached = false;
        if (enabled) mainHandler.postDelayed(hideAfterDetach, 250L);
    }

    void setEnabled(boolean enabled) {
        if (this.enabled == enabled) {
            if (enabled) {
                mainHandler.removeCallbacks(hideAfterDetach);
                scheduleBoundsUpdate();
            }
            return;
        }
        this.enabled = enabled;
        if (enabled) {
            mainHandler.removeCallbacks(hideAfterDetach);
            scheduleBoundsUpdate();
        } else {
            mainHandler.removeCallbacks(hideAfterDetach);
            placeholder.removeCallbacks(syncBounds);
            sendHideBroadcast();
        }
    }

    void showAppChooser() {
        final List<MapCandidate> candidates = findMapApps();
        if (candidates.isEmpty()) {
            setStatus("未找到可启动的地图或导航应用");
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            MapCandidate candidate = candidates.get(i);
            labels[i] = candidate.label + "\n" + candidate.packageName;
        }
        new AlertDialog.Builder(context)
                .setTitle("选择地图应用")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        selectMap(candidates.get(which));
                    }
                })
                .setNeutralButton("悬浮协议设置", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        showProtocolSettings();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showProtocolSettings() {
        protocolFields = new LinearLayout(context);
        protocolFields.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        protocolFields.setPadding(pad, dp(8), pad, dp(12));
        final EditText showAction = addProtocolField("显示 action",
                prefs.getMinimMapShowAction());
        final EditText hideAction = addProtocolField("隐藏 action",
                prefs.getMinimMapHideAction());
        final EditText xExtra = addProtocolField("X 字段", prefs.getMinimMapXExtra());
        final EditText yExtra = addProtocolField("Y 字段", prefs.getMinimMapYExtra());
        final EditText rightExtra = addProtocolField("W / 右边界字段",
                prefs.getMinimMapRightExtra());
        final EditText bottomExtra = addProtocolField("H / 下边界字段",
                prefs.getMinimMapBottomExtra());
        final CheckBox useRightBottom = new CheckBox(context);
        useRightBottom.setText("W/H 发送右/下边界（布丁协议默认）");
        useRightBottom.setChecked(prefs.getMinimMapUseRightBottom());
        protocolFields.addView(useRightBottom);

        ScrollView scroll = new ScrollView(context);
        scroll.addView(protocolFields);
        final AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle("悬浮地图广播协议")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            public void onShow(DialogInterface ignored) {
                Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                save.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View view) {
                        String show = value(showAction);
                        String hide = value(hideAction);
                        String x = value(xExtra);
                        String y = value(yExtra);
                        String right = value(rightExtra);
                        String bottom = value(bottomExtra);
                        if (show.length() == 0 || x.length() == 0 || y.length() == 0
                                || right.length() == 0
                                || bottom.length() == 0) {
                            setStatus("悬浮协议字段不能为空");
                            return;
                        }
                        if (mapShown) sendHideBroadcast();
                        prefs.setMinimMapBroadcastProtocol(show, hide, x, y, right, bottom,
                                useRightBottom.isChecked());
                        mapShown = false;
                        lastPackage = null;
                        setStatus("悬浮协议已保存");
                        dialog.dismiss();
                        scheduleBoundsUpdate();
                    }
                });
            }
        });
        dialog.show();
    }

    private LinearLayout protocolFields;

    private EditText addProtocolField(String label, String value) {
        TextView title = new TextView(context);
        title.setText(label);
        title.setTextSize(12);
        protocolFields.addView(title);

        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setText(value);
        protocolFields.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42)));
        return input;
    }

    private void loadSavedOrDefaultMap() {
        List<MapCandidate> candidates = findMapApps();
        String savedPackage = prefs.getMinimMapAppPackage();
        for (MapCandidate candidate : candidates) {
            if (candidate.packageName.equals(savedPackage)) {
                setSelectedMap(candidate);
                return;
            }
        }
        for (MapCandidate candidate : candidates) {
            if (candidate.supportsDefaultProtocol) {
                selectMap(candidate);
                return;
            }
        }
        if (!candidates.isEmpty()) {
            selectMap(candidates.get(0));
        } else {
            setSelectedMap(null);
        }
    }

    private void selectMap(MapCandidate candidate) {
        if (mapShown) sendHideBroadcast();
        selectedPackage = candidate.packageName;
        selectedLabel = candidate.label;
        selectedSupportsDefaultProtocol = candidate.supportsDefaultProtocol;
        prefs.setMinimMapApp(selectedPackage);
        selectedMap.setText(candidate.label);
        status.setVisibility(View.GONE);
        mapShown = false;
        lastPackage = null;
        scheduleBoundsUpdate();
    }

    private void setSelectedMap(MapCandidate candidate) {
        selectedPackage = candidate == null ? "" : candidate.packageName;
        selectedLabel = candidate == null ? "" : candidate.label;
        selectedSupportsDefaultProtocol =
                candidate != null && candidate.supportsDefaultProtocol;
        prefs.setMinimMapApp(selectedPackage);
        selectedMap.setText(selectedLabel.length() == 0 ? "未选择地图" : selectedLabel);
        if (selectedPackage.length() == 0) {
            setStatus("未找到地图应用，请选择或安装高德悬浮版");
        } else {
            status.setVisibility(View.GONE);
        }
    }

    private void scheduleBoundsUpdate() {
        if (!attached || !enabled) return;
        placeholder.removeCallbacks(syncBounds);
        placeholder.postDelayed(syncBounds, UPDATE_DELAY_MS);
    }

    private void sendBoundsIfNeeded() {
        if (!enabled || !placeholder.isShown()) {
            if (mapShown) sendHideBroadcast();
            return;
        }
        if (selectedPackage.length() == 0) {
            setStatus("请先选择地图应用");
            return;
        }

        String showAction = prefs.getMinimMapShowAction();
        String xKey = prefs.getMinimMapXExtra();
        String yKey = prefs.getMinimMapYExtra();
        String rightKey = prefs.getMinimMapRightExtra();
        String bottomKey = prefs.getMinimMapBottomExtra();
        if (showAction.length() == 0 || xKey.length() == 0
                || yKey.length() == 0 || rightKey.length() == 0 || bottomKey.length() == 0) {
            setStatus("悬浮协议字段不能为空");
            return;
        }
        if (!supportsDefaultProtocol() && !isCustomProtocol()) {
            if (mapShown) sendHideBroadcast();
            setStatus("该地图未配置布丁悬浮协议，请选高德悬浮版或配置协议");
            return;
        }

        int width = placeholder.getWidth();
        int height = placeholder.getHeight();
        if (width <= 0 || height <= 0) return;
        int[] location = new int[2];
        placeholder.getLocationOnScreen(location);
        int x = location[0];
        int y = location[1];
        Rect bounds = new Rect(x, y, x + width, y + height);
        // The Budi floating-map protocol names these extras w/h but expects right/bottom edges.
        int right = prefs.getMinimMapUseRightBottom() ? bounds.right : width;
        int bottom = prefs.getMinimMapUseRightBottom() ? bounds.bottom : height;
        if (mapShown && selectedPackage.equals(lastPackage)
                && x == lastX && y == lastY && right == lastRight && bottom == lastBottom) {
            return;
        }

        Intent show = new Intent(showAction).setPackage(selectedPackage);
        show.putExtra(xKey, x);
        show.putExtra(yKey, y);
        show.putExtra(rightKey, right);
        show.putExtra(bottomKey, bottom);
        try {
            context.sendBroadcast(show);
            mapShown = true;
            lastPackage = selectedPackage;
            lastX = x;
            lastY = y;
            lastRight = right;
            lastBottom = bottom;
            setStatus(supportsDefaultProtocol()
                    ? "若未显示地图，请检查高德悬浮版及其悬浮权限"
                    : "若未显示地图，请确认所选应用支持此广播协议");
        } catch (SecurityException e) {
            Log.e(TAG, "Map app rejected the floating-window broadcast", e);
            setStatus("系统拒绝悬浮地图广播，请检查应用权限");
        }
    }

    private void sendHideBroadcast() {
        String hideAction = prefs.getMinimMapHideAction();
        if (selectedPackage.length() == 0 || hideAction.length() == 0) {
            mapShown = false;
            return;
        }
        try {
            context.sendBroadcast(new Intent(hideAction).setPackage(selectedPackage));
        } catch (SecurityException e) {
            Log.e(TAG, "Map app rejected the floating-window hide broadcast", e);
        }
        mapShown = false;
        lastPackage = null;
    }

    private boolean supportsDefaultProtocol() {
        return selectedSupportsDefaultProtocol;
    }

    private boolean isCustomProtocol() {
        return !Prefs.DEFAULT_MINIM_MAP_SHOW_ACTION.equals(prefs.getMinimMapShowAction())
                || !Prefs.DEFAULT_MINIM_MAP_HIDE_ACTION.equals(prefs.getMinimMapHideAction())
                || !Prefs.DEFAULT_MINIM_MAP_X_EXTRA.equals(prefs.getMinimMapXExtra())
                || !Prefs.DEFAULT_MINIM_MAP_Y_EXTRA.equals(prefs.getMinimMapYExtra())
                || !Prefs.DEFAULT_MINIM_MAP_RIGHT_EXTRA.equals(prefs.getMinimMapRightExtra())
                || !Prefs.DEFAULT_MINIM_MAP_BOTTOM_EXTRA.equals(prefs.getMinimMapBottomExtra())
                || !prefs.getMinimMapUseRightBottom();
    }

    private List<MapCandidate> findMapApps() {
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = packageManager.queryIntentActivities(launcherIntent, 0);
        ArrayList<MapCandidate> candidates = new ArrayList<MapCandidate>();
        Set<String> seen = new HashSet<String>();
        for (ResolveInfo resolveInfo : resolved) {
            if (resolveInfo.activityInfo == null) continue;
            String packageName = resolveInfo.activityInfo.packageName;
            if (packageName.equals(context.getPackageName()) || !seen.add(packageName)) continue;
            CharSequence appLabel = resolveInfo.loadLabel(packageManager);
            String label = appLabel == null ? packageName : appLabel.toString();
            String versionName = "";
            try {
                versionName = packageManager.getPackageInfo(packageName, 0).versionName;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            MapCandidate candidate = new MapCandidate(label, packageName, versionName);
            if (candidate.mapApp) candidates.add(candidate);
        }
        Collections.sort(candidates, new Comparator<MapCandidate>() {
            public int compare(MapCandidate left, MapCandidate right) {
                if (left.priority != right.priority) return left.priority - right.priority;
                return left.label.compareToIgnoreCase(right.label);
            }
        });
        return candidates;
    }

    private void setStatus(String message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private String value(EditText input) {
        return input.getText().toString().trim();
    }

    private int dp(float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class MapCandidate {
        final String label;
        final String packageName;
        final boolean mapApp;
        final boolean amapAuto;
        final boolean supportsDefaultProtocol;
        final int priority;

        MapCandidate(String label, String packageName, String versionName) {
            this.label = label;
            this.packageName = packageName;
            String searchable = (label + " " + packageName + " " + versionName)
                    .toLowerCase(Locale.US);
            amapAuto = searchable.contains("autonavi") || searchable.contains("amap")
                    || label.contains("高德");
            boolean floatingVersion = searchable.contains("悬浮") || searchable.contains("浮窗")
                    || searchable.contains("floating") || searchable.contains("9.1")
                    || searchable.contains("7.5");
            supportsDefaultProtocol = packageName.toLowerCase(Locale.US).contains("amapauto")
                    || floatingVersion && amapAuto;
            mapApp = amapAuto || searchable.contains("map") || searchable.contains("nav")
                    || searchable.contains("baidu") || searchable.contains("tencent")
                    || searchable.contains("地图") || searchable.contains("导航")
                    || searchable.contains("百度") || searchable.contains("腾讯");
            priority = supportsDefaultProtocol
                    ? (floatingVersion ? 0 : 1)
                    : amapAuto ? 2 : 3;
        }
    }
}
