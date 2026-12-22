package io.github.ybshayu.ns.ui.minim;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Presents a resizable launcher placeholder and opens the installed AMap app
 * using that region as launch bounds when the system supports freeform windows.
 * Android does not permit one app to render another app's activity inside its
 * own overlay; a compatible AMap floating build or system freeform support is
 * required for a map window beside the launcher.
 */
final class MinimMapOverlay {
    private static final String TAG = "MinimMapOverlay";
    private static final String PREFS = "nisa_minim_map_window";
    private static final String KEY_X = "x";
    private static final String KEY_Y = "y";
    private static final String KEY_W = "width";
    private static final String KEY_H = "height";
    private static final String[] MAP_PACKAGES = {
            "com.autonavi.amapauto", "com.autonavi.minimap"
    };

    private final Context context;
    private final FrameLayout placeholder;
    private final WindowManager windowManager;
    private final SharedPreferences preferences;
    private final View outline;
    private final View toolbar;
    private final View resizeHandle;
    private WindowManager.LayoutParams outlineParams;
    private WindowManager.LayoutParams toolbarParams;
    private WindowManager.LayoutParams resizeParams;
    private boolean attached;
    private boolean enabled;
    private boolean showing;
    private boolean savedGeometry;
    private boolean geometryInitialized;
    private int x;
    private int y;
    private int width;
    private int height;
    private int startX;
    private int startY;
    private int startWidth;
    private int startHeight;
    private float downX;
    private float downY;

    MinimMapOverlay(Context context, FrameLayout placeholder) {
        this.context = context;
        this.placeholder = placeholder;
        windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        savedGeometry = preferences.contains(KEY_X) && preferences.contains(KEY_Y)
                && preferences.contains(KEY_W) && preferences.contains(KEY_H);
        if (savedGeometry) {
            x = preferences.getInt(KEY_X, 0);
            y = preferences.getInt(KEY_Y, 0);
            width = preferences.getInt(KEY_W, 0);
            height = preferences.getInt(KEY_H, 0);
            geometryInitialized = width > 0 && height > 0;
            savedGeometry = geometryInitialized;
        }

        outline = createOutline();
        toolbar = createToolbar();
        resizeHandle = createResizeHandle();
        installPlaceholder();
    }

    void attach() {
        if (attached) return;
        attached = true;
        placeholder.addOnLayoutChangeListener(layoutListener);
        if (placeholder.getWidth() > 0 && placeholder.getHeight() > 0) {
            updateGeometryFromPlaceholder();
        }
        updatePlaceholder();
    }

    void detach() {
        if (!attached) return;
        placeholder.removeOnLayoutChangeListener(layoutListener);
        attached = false;
        hide();
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (enabled) show();
        else hide();
    }

    void show() {
        if (!attached || !enabled || showing || placeholder.getVisibility() != View.VISIBLE
                || placeholder.getWidth() <= 0 || placeholder.getHeight() <= 0) return;
        if (!canDrawOverlays()) {
            updatePlaceholder();
            return;
        }
        if (!geometryInitialized) updateGeometryFromPlaceholder();
        buildWindowParams();
        try {
            windowManager.addView(outline, outlineParams);
            windowManager.addView(toolbar, toolbarParams);
            windowManager.addView(resizeHandle, resizeParams);
            showing = true;
            placeholder.setVisibility(View.INVISIBLE);
        } catch (WindowManager.BadTokenException e) {
            removeWindowViews();
            Log.e(TAG, "Unable to show map window controls", e);
            Toast.makeText(context, "无法显示地图悬浮控件，请检查悬浮窗权限", Toast.LENGTH_LONG).show();
        } catch (SecurityException e) {
            removeWindowViews();
            Log.e(TAG, "Overlay permission was revoked", e);
            updatePlaceholder();
        }
    }

    private Bundle createLaunchOptions() {
        if (Build.VERSION.SDK_INT < 24) return null;
        try {
            Class<?> optionsClass = Class.forName("android.app.ActivityOptions");
            Object options = optionsClass.getMethod("makeBasic").invoke(null);
            optionsClass.getMethod("setLaunchBounds", Rect.class)
                    .invoke(options, new Rect(x, y, x + width, y + height));
            return (Bundle) optionsClass.getMethod("toBundle").invoke(options);
        } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                 | java.lang.reflect.InvocationTargetException e) {
            Log.i(TAG, "ActivityOptions launch bounds are unavailable", e);
            return null;
        }
    }

    void hide() {
        if (!showing) return;
        removeWindowViews();
        showing = false;
        if (placeholder.getVisibility() != View.VISIBLE) {
            placeholder.setVisibility(View.VISIBLE);
        }
        updatePlaceholder();
    }

    private void removeWindowViews() {
        removeWindowView(resizeHandle);
        removeWindowView(toolbar);
        removeWindowView(outline);
    }

    private void removeWindowView(View view) {
        try {
            windowManager.removeView(view);
        } catch (IllegalArgumentException ignored) {
            // A partial add may fail; remove only views that reached WindowManager.
        }
    }

    private boolean canDrawOverlays() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            return (Boolean) Settings.class.getMethod("canDrawOverlays", Context.class)
                    .invoke(null, context);
        } catch (NoSuchMethodException | IllegalAccessException
                 | java.lang.reflect.InvocationTargetException e) {
            Log.e(TAG, "Unable to check overlay permission", e);
            return false;
        }
    }

    private void buildWindowParams() {
        // TYPE_APPLICATION_OVERLAY was added in API 26; use its stable value
        // so this source continues to compile against the project's API 19 jar.
        int type = Build.VERSION.SDK_INT >= 26 ? 2038 : WindowManager.LayoutParams.TYPE_PHONE;
        int commonFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        outlineParams = new WindowManager.LayoutParams(width, height, type, commonFlags
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
        toolbarParams = new WindowManager.LayoutParams(width, dp(44), type, commonFlags,
                PixelFormat.TRANSLUCENT);
        resizeParams = new WindowManager.LayoutParams(dp(48), dp(48), type, commonFlags,
                PixelFormat.TRANSLUCENT);
        setPosition(outlineParams, x, y);
        setPosition(toolbarParams, x, y);
        setPosition(resizeParams, x + width - dp(48), y + height - dp(48));
    }

    private void setPosition(WindowManager.LayoutParams params, int left, int top) {
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = left;
        params.y = top;
    }

    private void updateWindowPositions() {
        if (!showing) return;
        setPosition(outlineParams, x, y);
        setPosition(toolbarParams, x, y);
        setPosition(resizeParams, x + width - dp(48), y + height - dp(48));
        outlineParams.width = width;
        outlineParams.height = height;
        toolbarParams.width = width;
        windowManager.updateViewLayout(outline, outlineParams);
        windowManager.updateViewLayout(toolbar, toolbarParams);
        windowManager.updateViewLayout(resizeHandle, resizeParams);
    }

    private final View.OnLayoutChangeListener layoutListener = new View.OnLayoutChangeListener() {
        public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            if (right <= left || bottom <= top) return;
            if (!geometryInitialized || !savedGeometry) {
                updateGeometryFromPlaceholder();
            } else {
                clampGeometry();
            }
            updateWindowPositions();
            if (enabled && !showing) show();
        }
    };

    private void updateGeometryFromPlaceholder() {
        int[] location = new int[2];
        placeholder.getLocationOnScreen(location);
        if (!geometryInitialized || !savedGeometry) {
            x = location[0];
            y = location[1];
            width = placeholder.getWidth();
            height = placeholder.getHeight();
            geometryInitialized = true;
        }
        clampGeometry();
        updateWindowPositions();
    }

    private void clampGeometry() {
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        int minWidth = Math.min(dp(240), screenWidth);
        int minHeight = Math.min(dp(160), screenHeight);
        width = Math.max(minWidth, Math.min(width, screenWidth));
        height = Math.max(minHeight, Math.min(height, screenHeight));
        x = Math.max(0, Math.min(x, Math.max(0, screenWidth - width)));
        y = Math.max(0, Math.min(y, Math.max(0, screenHeight - height)));
    }

    private void persistGeometry() {
        preferences.edit().putInt(KEY_X, x).putInt(KEY_Y, y)
                .putInt(KEY_W, width).putInt(KEY_H, height).apply();
        savedGeometry = true;
    }

    private View createOutline() {
        View view = new View(context);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setStroke(dp(2), 0xCC61B4FF);
        border.setCornerRadius(dp(12));
        view.setBackground(border);
        return view;
    }

    private View createToolbar() {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(3), dp(4), dp(3));
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xE6222B36);
        background.setCornerRadius(dp(10));
        row.setBackground(background);

        TextView move = label("↕  地图窗口");
        move.setGravity(Gravity.CENTER_VERTICAL);
        move.setOnTouchListener(new DragTouchListener(false));
        row.addView(move, new LinearLayout.LayoutParams(0, -1, 1f));

        TextView launch = label("打开高德");
        launch.setGravity(Gravity.CENTER);
        launch.setBackground(buttonBackground());
        launch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                launchMap();
            }
        });
        row.addView(launch, new LinearLayout.LayoutParams(dp(92), -1));
        return row;
    }

    private View createResizeHandle() {
        TextView handle = label("◢");
        handle.setTextSize(24);
        handle.setGravity(Gravity.CENTER);
        handle.setBackground(buttonBackground());
        handle.setOnTouchListener(new DragTouchListener(true));
        return handle;
    }

    private TextView label(String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextColor(Color.WHITE);
        view.setTextSize(13);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        return view;
    }

    private GradientDrawable buttonBackground() {
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xFF2878C8);
        background.setCornerRadius(dp(8));
        return background;
    }

    private final class DragTouchListener implements View.OnTouchListener {
        private final boolean resize;

        DragTouchListener(boolean resize) {
            this.resize = resize;
        }

        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startX = x;
                    startY = y;
                    startWidth = width;
                    startHeight = height;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) (event.getRawX() - downX);
                    int dy = (int) (event.getRawY() - downY);
                    if (resize) {
                        width = Math.max(dp(240), startWidth + dx);
                        height = Math.max(dp(160), startHeight + dy);
                    } else {
                        x = startX + dx;
                        y = startY + dy;
                    }
                    clampGeometry();
                    updateWindowPositions();
                    return true;
                case MotionEvent.ACTION_UP:
                    persistGeometry();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    return true;
                default:
                    return true;
            }
        }
    }

    private void installPlaceholder() {
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = label("本地高德地图窗口");
        title.setTextColor(MinimSkin.tx());
        title.setTextSize(17);
        content.addView(title);

        TextView note = label("地图由外部高德应用提供；小窗需系统自由窗口支持");
        note.setTextColor(MinimSkin.tx2());
        note.setTextSize(12);
        note.setSingleLine(false);
        content.addView(note, new LinearLayout.LayoutParams(-1, -2));

        TextView permission = label("悬浮窗授权");
        permission.setTextColor(Color.WHITE);
        permission.setBackground(buttonBackground());
        permission.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                requestOverlayPermission();
            }
        });
        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(-2, dp(40));
        buttonLp.topMargin = dp(8);
        content.addView(permission, buttonLp);

        TextView launch = label("打开本地高德");
        launch.setTextColor(Color.WHITE);
        launch.setBackground(buttonBackground());
        launch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                launchMap();
            }
        });
        buttonLp = new LinearLayout.LayoutParams(-2, dp(40));
        buttonLp.topMargin = dp(6);
        content.addView(launch, buttonLp);
        placeholder.addView(content, new FrameLayout.LayoutParams(-1, -1));
    }

    private void updatePlaceholder() {
        if (placeholder.getChildCount() == 0) return;
        LinearLayout content = (LinearLayout) placeholder.getChildAt(0);
        View permission = content.getChildAt(2);
        permission.setVisibility(canDrawOverlays() ? View.GONE : View.VISIBLE);
    }

    private void requestOverlayPermission() {
        if (Build.VERSION.SDK_INT < 23 || canDrawOverlays()) {
            show();
            return;
        }
        Intent settings = new Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION",
                Uri.parse("package:" + context.getPackageName()));
        settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(settings);
        } catch (ActivityNotFoundException e) {
            Log.e(TAG, "Overlay permission settings are unavailable", e);
            Toast.makeText(context, "系统未提供悬浮窗授权页面，请到应用权限设置中手动开启", Toast.LENGTH_LONG).show();
        }
    }

    private void launchMap() {
        Intent mapIntent = null;
        for (String packageName : MAP_PACKAGES) {
            mapIntent = context.getPackageManager().getLaunchIntentForPackage(packageName);
            if (mapIntent != null) break;
        }
        if (mapIntent == null) {
            Toast.makeText(context, "未找到本地高德车机版或高德地图，请先安装", Toast.LENGTH_LONG).show();
            return;
        }

        mapIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            Bundle launchOptions = createLaunchOptions();
            if (launchOptions != null) {
                context.startActivity(mapIntent, launchOptions);
                Toast.makeText(context,
                        "已尝试按当前区域打开；若仍全屏，请启用系统自由窗口或使用高德悬浮版",
                        Toast.LENGTH_LONG).show();
            } else {
                context.startActivity(mapIntent);
                Toast.makeText(context, "当前系统不支持窗口边界，请使用高德悬浮版或系统自由窗口",
                        Toast.LENGTH_LONG).show();
            }
        } catch (ActivityNotFoundException e) {
            Log.e(TAG, "Installed AMap app has no launchable activity", e);
            Toast.makeText(context, "无法启动本地高德应用", Toast.LENGTH_LONG).show();
        } catch (SecurityException e) {
            Log.e(TAG, "Permission denied while starting AMap", e);
            Toast.makeText(context, "系统拒绝启动高德应用，请检查应用权限", Toast.LENGTH_LONG).show();
        }
    }

    private int dp(float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
