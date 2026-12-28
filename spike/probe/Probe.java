package space.opsio.kzprobe;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class Probe extends Activity {
    static final String TARGET = "space.opsio.kzfixture";
    private static Runnable pendingWindow;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button cover;
    private long start;

    static void onFixtureWindow() {
        if (pendingWindow != null) pendingWindow.run();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(24, 110, 24, 110);
        scroll.addView(list);
        status = new TextView(this);
        list.addView(status);
        add(list, "Usage test", () -> test(false, false, false));
        add(list, "Accessibility test", () -> test(true, false, false));
        add(list, "Direct handoff", () -> launch(false, false));
        add(list, "Link handoff", () -> launch(true, false));
        add(list, "Separate task", () -> launch(false, true));
        if (getSystemService(DevicePolicyManager.class).isDeviceOwnerApp(getPackageName())) {
            if (this instanceof ManagedHome) {
                add(list, "Stop managed Home", this::stopHome);
            } else {
                add(list, "Start lock task", this::lock);
                add(list, "Stop lock task", this::stopLockTask);
                add(list, "Start managed Home", this::startHome);
            }
            add(list, "Adjacent task", () -> launch(false, true, true));
        } else {
            add(list, "Usage link", () -> test(false, true, false));
            add(list, "Accessibility link", () -> test(true, true, false));
            add(list, "Usage adjacent", () -> test(false, false, true));
            add(list, "Accessibility adjacent", () -> test(true, false, true));
            add(list, "Usage access settings", () -> settings(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            add(list, "Overlay settings", () -> settings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            add(list, "Accessibility settings", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        }
        setContentView(scroll);
    }

    private void add(LinearLayout list, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(v -> action.run());
        list.addView(button);
    }

    private void settings(String action) {
        startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
    }

    private void configureLock() {
        DevicePolicyManager manager = getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(this, Admin.class);
        manager.setLockTaskPackages(admin, new String[]{getPackageName()});
        manager.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK);
    }

    private void lock() {
        configureLock();
        if (getSystemService(DevicePolicyManager.class).isLockTaskPermitted(getPackageName())) startLockTask();
    }

    private void startHome() {
        configureLock();
        ComponentName home = new ComponentName(this, ManagedHome.class);
        getPackageManager().setComponentEnabledSetting(home, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP);
        IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
        filter.addCategory(Intent.CATEGORY_HOME);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        getSystemService(DevicePolicyManager.class).addPersistentPreferredActivity(
                new ComponentName(this, Admin.class), filter, home);
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    private void stopHome() {
        DevicePolicyManager manager = getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(this, Admin.class);
        manager.clearPackagePersistentPreferredActivities(admin, getPackageName());
        manager.setLockTaskPackages(admin, new String[0]);
        manager.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE);
        getPackageManager().setComponentEnabledSetting(getComponentName(),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        finish();
    }

    private void launch(boolean link, boolean separate) {
        launch(link, separate, false);
    }

    private void launch(boolean link, boolean separate, boolean adjacent) {
        Intent intent = link ? new Intent(Intent.ACTION_VIEW, Uri.parse("kzfixture://sample")).setPackage(TARGET)
                : new Intent().setClassName(TARGET, TARGET + ".Target");
        if (separate) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (adjacent) intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        Log.i("KZSpike", "launch " + SystemClock.elapsedRealtime() + " lock="
                + getSystemService(ActivityManager.class).getLockTaskModeState());
        startActivity(intent);
    }

    private void test(boolean accessibility, boolean link, boolean adjacent) {
        if (!Settings.canDrawOverlays(this) || (!accessibility &&
                getSystemService(AppOpsManager.class).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        getApplicationInfo().uid, getPackageName()) != AppOpsManager.MODE_ALLOWED)) {
            status.setText("Grant the required test permissions first.");
            return;
        }
        start = System.currentTimeMillis();
        if (accessibility) pendingWindow = () -> showCover("accessibility");
        else handler.postDelayed(this::poll, 100);
        handler.postDelayed(() -> {
            Log.i("KZSpike", "timeout");
            clear();
        }, 5000);
        launch(link, adjacent, adjacent);
    }

    private void poll() {
        UsageEvents events = getSystemService(UsageStatsManager.class).queryEvents(start, System.currentTimeMillis());
        UsageEvents.Event event = new UsageEvents.Event();
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED && TARGET.equals(event.getPackageName())) {
                showCover("usage");
                return;
            }
        }
        handler.postDelayed(this::poll, 100);
    }

    private void showCover(String method) {
        clear();
        cover = new Button(this);
        cover.setBackgroundColor(Color.DKGRAY);
        cover.setTextColor(Color.WHITE);
        cover.setText("Test cover • Tap to dismiss • 3 seconds");
        cover.setOnClickListener(v -> clear());
        cover.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
            boolean recorded;
            public void onDraw() {
                if (!recorded) Log.i("KZSpike", method + " " + SystemClock.elapsedRealtime());
                recorded = true;
            }
        });
        getWindowManager().addView(cover, new WindowManager.LayoutParams(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE));
        handler.postDelayed(this::clear, 3000);
    }

    private void clear() {
        pendingWindow = null;
        handler.removeCallbacksAndMessages(null);
        if (cover != null) getWindowManager().removeView(cover);
        cover = null;
    }

    @Override public void onResume() {
        super.onResume();
        clear();
        status.setText("KZ test • Session only • Back returns here");
    }

    @Override public void onDestroy() {
        clear();
        super.onDestroy();
    }
}
