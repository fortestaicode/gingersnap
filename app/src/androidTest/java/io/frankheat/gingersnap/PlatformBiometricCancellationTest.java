package io.frankheat.gingersnap;

import android.os.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Isolates platform cancellation behavior from AndroidX and the app lock state machine. */
@RunWith(AndroidJUnit4.class)
public class PlatformBiometricCancellationTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Test
    public void nativeCancellationDismissesItsDialog() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= 30);
        CancellationSignal cancellation = new CancellationSignal();
        CountDownLatch canceled = new CountDownLatch(1);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a ->
                            new android.hardware.biometrics.BiometricPrompt.Builder(a)
                                    .setTitle("Gingersnap cancellation check")
                                    .setAllowedAuthenticators(
                                            androidx.biometric.BiometricManager.Authenticators
                                                            .BIOMETRIC_STRONG
                                                    | androidx.biometric.BiometricManager
                                                            .Authenticators.DEVICE_CREDENTIAL)
                                    .build()
                                    .authenticate(
                                            cancellation,
                                            a.getMainExecutor(),
                                            new android.hardware.biometrics.BiometricPrompt
                                                    .AuthenticationCallback() {
                                                @Override
                                                public void onAuthenticationError(
                                                        int code, CharSequence message) {
                                                    canceled.countDown();
                                                }
                                            }));
            AppLockTestUi.waitForNativePrompt();
            Thread.sleep(700);
            scenario.onActivity(a -> cancellation.cancel());
            assertTrue("No cancellation callback", canceled.await(5, TimeUnit.SECONDS));
            AppLockTestUi.assertNoOrphanPrompt();
        } finally {
            AppLockTestUi.cancelNativePrompt();
        }
    }

    @Test
    public void androidxCancellationDismissesItsDialog() throws Exception {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= 30);
        var prompt =
                new java.util.concurrent.atomic.AtomicReference<
                        androidx.biometric.BiometricPrompt>();
        CountDownLatch canceled = new CountDownLatch(1);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var value =
                                new androidx.biometric.BiometricPrompt(
                                        a,
                                        a.getMainExecutor(),
                                        new androidx.biometric.BiometricPrompt
                                                .AuthenticationCallback() {
                                            @Override
                                            public void onAuthenticationError(
                                                    int code, CharSequence message) {
                                                canceled.countDown();
                                            }
                                        });
                        prompt.set(value);
                        value.authenticate(
                                new androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                                        .setTitle("Gingersnap AndroidX cancellation check")
                                        .setAllowedAuthenticators(
                                                androidx.biometric.BiometricManager.Authenticators
                                                                .BIOMETRIC_STRONG
                                                        | androidx.biometric.BiometricManager
                                                                .Authenticators.DEVICE_CREDENTIAL)
                                        .build());
                    });
            AppLockTestUi.waitForNativePrompt();
            Thread.sleep(700);
            scenario.onActivity(a -> prompt.get().cancelAuthentication());
            assertTrue("No AndroidX cancellation callback", canceled.await(5, TimeUnit.SECONDS));
            AppLockTestUi.assertNoOrphanPrompt();
        } finally {
            AppLockTestUi.cancelNativePrompt();
        }
    }
}
