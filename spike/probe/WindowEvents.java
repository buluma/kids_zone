package space.opsio.kzprobe;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

public class WindowEvents extends AccessibilityService {
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (Probe.TARGET.contentEquals(event.getPackageName())) Probe.onFixtureWindow();
    }

    @Override public void onInterrupt() {}
}
