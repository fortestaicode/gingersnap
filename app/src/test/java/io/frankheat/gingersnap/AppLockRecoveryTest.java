package io.frankheat.gingersnap;

import androidx.biometric.BiometricPrompt;
import org.junit.Test;
import static org.junit.Assert.*;

public class AppLockRecoveryTest {
    @Test
    public void cancellationAndTimeoutDoNotOpenAnotherPrompt() {
        for (int sdk : new int[] {26, 28, 29, 30, 35})
            for (int error :
                    new int[] {
                        BiometricPrompt.ERROR_CANCELED,
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_TIMEOUT
                    }) assertFalse(AppLockRecovery.credentials(error, sdk));
    }

    @Test
    public void lockoutAndUnavailableSensorsStillAllowSystemCredentials() {
        for (int sdk : new int[] {26, 28, 29, 30, 35})
            for (int error :
                    new int[] {
                        BiometricPrompt.ERROR_LOCKOUT,
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                        BiometricPrompt.ERROR_HW_UNAVAILABLE,
                        BiometricPrompt.ERROR_HW_NOT_PRESENT,
                        BiometricPrompt.ERROR_NO_BIOMETRICS,
                        BiometricPrompt.ERROR_SECURITY_UPDATE_REQUIRED
                    }) assertTrue(AppLockRecovery.credentials(error, sdk));
    }

    @Test
    public void theLegacyNegativeButtonSelectsTheCredentialFallback() {
        assertTrue(AppLockRecovery.credentials(BiometricPrompt.ERROR_NEGATIVE_BUTTON, 29));
        assertFalse(AppLockRecovery.credentials(BiometricPrompt.ERROR_NEGATIVE_BUTTON, 30));
    }

    @Test
    public void onlyCancellationDuringStartupWaitsForTheSystemWindow() {
        assertEquals(1000, AppLockRecovery.cancellationDelay(10, 10));
        assertEquals(500, AppLockRecovery.cancellationDelay(10, 510));
        assertEquals(0, AppLockRecovery.cancellationDelay(10, 1010));
        assertEquals(0, AppLockRecovery.cancellationDelay(10, 99999));
    }
}
