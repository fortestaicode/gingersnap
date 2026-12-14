package io.frankheat.gingersnap;

import androidx.biometric.BiometricPrompt;

/** Recover sensor-only failures through Android credentials, never through a local bypass. */
final class AppLockRecovery {
    // A client cancellation during system-dialog startup can leave a pending system window.
    // Only early cancellation waits; ordinary authentication and later cancellation do not.
    static long cancellationDelay(long started, long now) {
        return Math.max(0, 1000 - Math.max(0, now - started));
    }

    static boolean credentials(int error, int sdk) {
        return sdk < 30 && error == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                || error == BiometricPrompt.ERROR_LOCKOUT
                || error == BiometricPrompt.ERROR_LOCKOUT_PERMANENT
                || error == BiometricPrompt.ERROR_HW_UNAVAILABLE
                || error == BiometricPrompt.ERROR_HW_NOT_PRESENT
                || error == BiometricPrompt.ERROR_NO_BIOMETRICS
                || error == BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED;
    }
}
