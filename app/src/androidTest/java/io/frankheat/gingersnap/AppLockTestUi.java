package io.frankheat.gingersnap;

import androidx.test.platform.app.InstrumentationRegistry;
import static org.junit.Assert.*;

/** A closed gate must not leave a modal System UI prompt over the next screen/test. */
final class AppLockTestUi {
    private static boolean biometricPrompt() {
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = ui.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        var root = ui.getRootInActiveWindow();
        return root != null
                && root.getPackageName() != null
                && "com.android.systemui".contentEquals(root.getPackageName())
                && !root.findAccessibilityNodeInfosByViewId(
                                "com.android.systemui:id/biometric_icon")
                        .isEmpty();
    }

    static void waitForNativePrompt() {
        long end = System.currentTimeMillis() + 6000;
        while (!biometricPrompt() && System.currentTimeMillis() < end) pause();
        assertTrue("The native biometric dialog did not appear", biometricPrompt());
    }

    static void cancelNativePrompt() {
        long end = System.currentTimeMillis() + 600;
        while (!biometricPrompt() && System.currentTimeMillis() < end) pause();
        if (biometricPrompt()) {
            InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation()
                    .performGlobalAction(
                            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            assertNoOrphanPrompt();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(40);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static void assertNoOrphanPrompt() {
        long end = System.currentTimeMillis() + 4000;
        while (biometricPrompt() && System.currentTimeMillis() < end)
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        assertFalse(
                "An orphan System UI biometric prompt remained after Activity cleanup",
                biometricPrompt());
    }
}
