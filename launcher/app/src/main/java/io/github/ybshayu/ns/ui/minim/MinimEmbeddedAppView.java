package io.github.ybshayu.ns.ui.minim;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.github.ybshayu.ns.data.Prefs;

/** Embeds a user-selected launcher activity in the navigation card when supported by Android. */
final class MinimEmbeddedAppView extends FrameLayout {
    private static final String TAG = "MinimEmbeddedAppView";
    private static final int SURFACE_RETRY_LIMIT = 60;

    private final Prefs prefs;
    private final PackageManager packageManager;
    private final TextView selectedApp;
    private final TextView status;

    private ComponentName selectedComponent;
    private String selectedPackage = "";
    private View activityView;
    private Method startActivityMethod;
    private Method isAttachedToDisplayMethod;
    private Method releaseMethod;
    private int surfaceAttempts;
    private boolean activityStarted;
    private boolean unsupported;

    private final Runnable startWhenReady = new Runnable() {
        public void run() {
            if (!isShown() || activityView == null || selectedComponent == null || activityStarted) {
                return;
            }
            if (getWidth() <= 0 || getHeight() <= 0 || activityView.getWidth() <= 0
                    || activityView.getHeight() <= 0 || getWindowToken() == null) {
                retryAfterLayout();
                return;
            }
            try {
                boolean ready = ((Boolean) isAttachedToDisplayMethod.invoke(activityView)).booleanValue();
                if (!ready) {
                    retryAfterLayout();
                    return;
                }
                Intent launch = packageManager.getLaunchIntentForPackage(selectedPackage);
                if (launch == null) {
                    showUnsupported(null);
                    return;
                }
                launch.setComponent(selectedComponent);
                startActivityMethod.invoke(activityView, launch);
                activityStarted = true;
                status.setVisibility(GONE);
            } catch (IllegalAccessException e) {
                showUnsupported(e);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IllegalStateException && surfaceAttempts < SURFACE_RETRY_LIMIT) {
                    retryAfterLayout();
                } else {
                    showUnsupported(cause == null ? e : cause);
                }
            } catch (SecurityException e) {
                showUnsupported(e);
            }
        }
    };

    MinimEmbeddedAppView(Context context, Prefs prefs) {
        super(context);
        this.prefs = prefs;
        packageManager = context.getPackageManager();
        setClipChildren(true);
        setClipToPadding(true);
        setBackgroundColor(0x11000000);

        LinearLayout toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(9), 0, dp(5), 0);
        GradientDrawable toolbarBackground = new GradientDrawable();
        toolbarBackground.setColor(0xD9232B35);
        toolbarBackground.setCornerRadius(dp(7));
        toolbar.setBackground(toolbarBackground);

        selectedApp = new TextView(context);
        selectedApp.setTextColor(Color.WHITE);
        selectedApp.setTextSize(12);
        selectedApp.setSingleLine(true);
        selectedApp.setEllipsize(android.text.TextUtils.TruncateAt.END);
        toolbar.addView(selectedApp, new LinearLayout.LayoutParams(0, -1, 1f));

        TextView choose = new TextView(context);
        choose.setText("选择应用");
        choose.setTextColor(Color.WHITE);
        choose.setTextSize(12);
        choose.setGravity(Gravity.CENTER);
        GradientDrawable chooseBackground = new GradientDrawable();
        chooseBackground.setColor(0xFF2878C8);
        chooseBackground.setCornerRadius(dp(6));
        choose.setBackground(chooseBackground);
        choose.setPadding(dp(9), 0, dp(9), 0);
        choose.setOnClickListener(new OnClickListener() {
            public void onClick(View view) {
                showAppChooser();
            }
        });
        toolbar.addView(choose, new LinearLayout.LayoutParams(-2, dp(30)));
        addView(toolbar, new FrameLayout.LayoutParams(-1, dp(38), Gravity.TOP));

        status = new TextView(context);
        status.setTextColor(Color.WHITE);
        status.setTextSize(14);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable statusBackground = new GradientDrawable();
        statusBackground.setColor(0xB9222B35);
        statusBackground.setCornerRadius(dp(8));
        status.setBackground(statusBackground);
        LayoutParams statusLp = new LayoutParams(-2, -2, Gravity.CENTER);
        statusLp.leftMargin = dp(12);
        statusLp.rightMargin = dp(12);
        addView(status, statusLp);

        loadSavedOrDefaultApp();
    }

    private void loadSavedOrDefaultApp() {
        List<AppCandidate> candidates = findLaunchableApps();
        String savedPackage = prefs.getMinimEmbeddedAppPackage();
        ComponentName savedComponent = ComponentName.unflattenFromString(
                prefs.getMinimEmbeddedAppComponent());
        if (savedComponent != null && savedComponent.getPackageName().equals(savedPackage)
                && isAvailable(savedComponent)) {
            selectedPackage = savedPackage;
            selectedComponent = savedComponent;
            updateSelectedLabel(savedComponent, candidates);
            status.setText("正在加载卡片内嵌应用…");
            status.setVisibility(VISIBLE);
            return;
        }

        AppCandidate defaultApp = null;
        for (AppCandidate candidate : candidates) {
            if (candidate.amap) {
                defaultApp = candidate;
                break;
            }
        }
        if (defaultApp != null) {
            saveSelection(defaultApp);
            status.setText("正在加载 " + defaultApp.label + "…");
        } else {
            prefs.setMinimEmbeddedApp("", "");
            selectedApp.setText("未选择应用");
            status.setText("未找到高德应用，请点“选择应用”选择其他地图或可启动应用");
        }
        status.setVisibility(VISIBLE);
    }

    private void updateSelectedLabel(ComponentName component, List<AppCandidate> candidates) {
        for (AppCandidate candidate : candidates) {
            if (candidate.component().equals(component)) {
                selectedApp.setText(candidate.label + " · " + candidate.packageName);
                return;
            }
        }
        selectedApp.setText(component.getPackageName());
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (isShown()) ensureActivityView();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(startWhenReady);
        releaseActivityView();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        boolean visible = isShown();
        if (!visible) {
            releaseActivityView();
            return;
        }
        ensureActivityView();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && isShown()) scheduleStart();
    }

    private void ensureActivityView() {
        if (selectedComponent == null || activityView != null || unsupported || !isShown()) return;
        if (Build.VERSION.SDK_INT < 26) {
            showUnsupported(null);
            return;
        }
        try {
            // ActivityView is a hidden framework API on this legacy-compiled app;
            // reflective access may be restricted by the device and is handled below.
            Class<?> activityViewClass = Class.forName("android.app.ActivityView");
            Constructor<?> constructor = activityViewClass.getConstructor(Context.class);
            Object instance = constructor.newInstance(findActivityContext(getContext()));
            if (!(instance instanceof View)) {
                throw new IllegalStateException("ActivityView is not a View");
            }
            startActivityMethod = activityViewClass.getMethod("startActivity", Intent.class);
            isAttachedToDisplayMethod = activityViewClass.getMethod("isAttachedToDisplay");
            releaseMethod = activityViewClass.getMethod("release");
            activityView = (View) instance;
            activityView.setVisibility(VISIBLE);
            addView(activityView, 0, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            surfaceAttempts = 0;
            scheduleStart();
        } catch (ClassNotFoundException e) {
            showUnsupported(e);
        } catch (NoSuchMethodException e) {
            showUnsupported(e);
        } catch (InstantiationException e) {
            showUnsupported(e);
        } catch (IllegalAccessException e) {
            showUnsupported(e);
        } catch (InvocationTargetException e) {
            showUnsupported(e.getCause() == null ? e : e.getCause());
        } catch (SecurityException e) {
            showUnsupported(e);
        } catch (IllegalArgumentException e) {
            showUnsupported(e);
        } catch (IllegalStateException e) {
            showUnsupported(e);
        } catch (LinkageError e) {
            showUnsupported(e);
        }
    }

    private Context findActivityContext(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        if (current instanceof Activity) return current;
        throw new IllegalStateException("ActivityView requires an Activity context");
    }

    private void scheduleStart() {
        if (activityView != null && selectedComponent != null && !activityStarted
                && !unsupported && isShown()) {
            removeCallbacks(startWhenReady);
            post(startWhenReady);
        }
    }

    private void retryAfterLayout() {
        if (++surfaceAttempts > SURFACE_RETRY_LIMIT) {
            showUnsupported(null);
            return;
        }
        postDelayed(startWhenReady, 100);
    }

    private void showUnsupported(Throwable error) {
        if (error != null) Log.e(TAG, "Unable to embed " + selectedPackage, error);
        unsupported = true;
        if (activityView != null) releaseActivityView();
        status.setText("该应用不支持卡片内嵌，请换一个应用或使用系统小窗");
        status.setVisibility(VISIBLE);
    }

    private void releaseActivityView() {
        removeCallbacks(startWhenReady);
        if (activityView != null) {
            if (releaseMethod != null) {
                try {
                    releaseMethod.invoke(activityView);
                } catch (IllegalAccessException e) {
                    Log.w(TAG, "Unable to release embedded activity", e);
                } catch (InvocationTargetException e) {
                    Log.w(TAG, "Unable to release embedded activity",
                            e.getCause() == null ? e : e.getCause());
                } catch (SecurityException e) {
                    Log.w(TAG, "Unable to release embedded activity", e);
                }
            }
            removeView(activityView);
        }
        activityView = null;
        startActivityMethod = null;
        isAttachedToDisplayMethod = null;
        releaseMethod = null;
        activityStarted = false;
        surfaceAttempts = 0;
    }

    private void showAppChooser() {
        final List<AppCandidate> candidates = findLaunchableApps();
        if (candidates.isEmpty()) {
            new AlertDialog.Builder(getContext())
                    .setTitle("选择应用")
                    .setMessage("没有找到可启动的应用")
                    .setPositiveButton("确定", null)
                    .show();
            return;
        }

        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            AppCandidate candidate = candidates.get(i);
            labels[i] = candidate.label + "\n" + candidate.packageName;
        }
        new AlertDialog.Builder(getContext())
                .setTitle("选择要嵌入的地图或应用")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        selectApp(candidates.get(which));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private List<AppCandidate> findLaunchableApps() {
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = packageManager.queryIntentActivities(launcherIntent, 0);
        final ArrayList<AppCandidate> candidates = new ArrayList<AppCandidate>();
        Set<String> seenPackages = new HashSet<String>();
        for (ResolveInfo resolveInfo : resolved) {
            ActivityInfo info = resolveInfo.activityInfo;
            if (info == null || info.packageName.equals(getContext().getPackageName())
                    || !seenPackages.add(info.packageName)) continue;
            CharSequence appLabel = resolveInfo.loadLabel(packageManager);
            String label = appLabel == null ? info.packageName : appLabel.toString();
            candidates.add(new AppCandidate(label, info.packageName, info.name));
        }
        Collections.sort(candidates, new Comparator<AppCandidate>() {
            public int compare(AppCandidate left, AppCandidate right) {
                if (left.priority != right.priority) return left.priority - right.priority;
                return left.label.compareToIgnoreCase(right.label);
            }
        });
        return candidates;
    }

    private boolean isAvailable(ComponentName component) {
        try {
            ActivityInfo info = packageManager.getActivityInfo(component, 0);
            return info.enabled && info.applicationInfo.enabled;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void selectApp(AppCandidate candidate) {
        releaseActivityView();
        unsupported = false;
        saveSelection(candidate);
        status.setText("正在加载 " + candidate.label + "…");
        status.setVisibility(VISIBLE);
        if (isShown()) ensureActivityView();
    }

    private void saveSelection(AppCandidate candidate) {
        selectedPackage = candidate.packageName;
        selectedComponent = candidate.component();
        prefs.setMinimEmbeddedApp(selectedPackage, selectedComponent.flattenToString());
        selectedApp.setText(candidate.label + " · " + candidate.packageName);
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static final class AppCandidate {
        final String label;
        final String packageName;
        final String activityName;
        final boolean amap;
        final int priority;

        AppCandidate(String label, String packageName, String activityName) {
            this.label = label;
            this.packageName = packageName;
            this.activityName = activityName;
            String searchable = (label + " " + packageName).toLowerCase(Locale.US);
            amap = packageName.toLowerCase(Locale.US).contains("autonavi")
                    || packageName.toLowerCase(Locale.US).contains("amap")
                    || packageName.toLowerCase(Locale.US).contains("gaode")
                    || label.contains("高德");
            boolean navigation = amap || searchable.contains("map")
                    || searchable.contains("navigation") || searchable.contains("navigator")
                    || searchable.contains("地图") || searchable.contains("导航");
            priority = amap ? 0 : navigation ? 1 : 2;
        }

        ComponentName component() {
            return new ComponentName(packageName, activityName);
        }
    }
}
