package io.frankheat.gingersnap;

import android.app.KeyguardManager;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;

/** Opaque, non-exported authentication surface. Cancel never reveals the workspace. */
public final class UnlockActivity extends AppCompatActivity {
    static final String ENABLE = "enable", DISABLE = "disable", UNLOCK = "unlock";
    private AppLock lock;
    private BiometricPrompt prompt;
    private ActivityResultLauncher<Intent> credential;
    private MaterialTextView status;
    private MaterialButton unlock;
    private AuthenticationModel model;
    private final Handler cancellationHandler = new Handler(Looper.getMainLooper());
    private int cancellationRetries;
    private long cancellationEpoch;
    private final Runnable cancelAgain =
            new Runnable() {
                public void run() {
                    if (model == null
                            || isFinishing()
                            || isDestroyed()
                            || !model.attempt.canceling()
                            || model.attempt.epoch() != cancellationEpoch) return;
                    if (++cancellationRetries <= 3) {
                        prompt.cancelAuthentication();
                        cancellationHandler.postDelayed(this, 300);
                    } else {
                        model.attempt.reset();
                        if (model.backgroundRequested) moveTaskToBack(true);
                        closeSurface();
                    }
                }
            };

    private void cancelPrompt() {
        if (prompt == null) return;
        cancellationHandler.removeCallbacks(cancelAgain);
        cancellationEpoch = model.attempt.epoch();
        cancellationRetries = 0;
        cancellationHandler.postDelayed(
                cancelAgain,
                AppLockRecovery.cancellationDelay(
                        model.promptStartedAt, SystemClock.elapsedRealtime()));
    }

    public static final class AuthenticationModel extends ViewModel {
        final AppLockAttempt attempt = new AppLockAttempt();
        boolean autoRequested = true, closeRequested, backgroundRequested;
        long promptStartedAt;
        CharSequence message;
    }

    private final Runnable lockObserver =
            () -> {
                if (model == null || isDestroyed() || isFinishing()) return;
                if (model.attempt.active()
                        && (model.attempt.epoch() != lock.epoch()
                                || !lock.visible() && model.attempt.prompting())) {
                    boolean cancel = model.attempt.cancel();
                    message(getString(R.string.app_lock_retry_required));
                    if (cancel) cancelPrompt();
                }
            };
    private String operation;

    static Intent intent(Context context, String operation) {
        return new Intent(context, UnlockActivity.class).putExtra("operation", operation);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(FontSizing.uiContext(base));
    }

    @Override
    protected void onApplyThemeResource(
            android.content.res.Resources.Theme theme, int resource, boolean first) {
        super.onApplyThemeResource(theme, resource, first);
        theme.applyStyle(new AppSettings(this).uiFont().overlay, true);
    }

    @Override
    public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        lock = AppLock.get(this);
        if (!lock.attachAuthentication(this)) {
            finish();
            return;
        }
        model = new ViewModelProvider(this).get(AuthenticationModel.class);
        operation = getIntent().getStringExtra("operation");
        if (!ENABLE.equals(operation) && !DISABLE.equals(operation)) operation = UNLOCK;
        credential =
                registerForActivityResult(
                        new ActivityResultContracts.StartActivityForResult(),
                        result -> {
                            if (result.getResultCode() == RESULT_OK)
                                success(AppLockAttempt.Channel.CREDENTIAL);
                            else {
                                model.attempt.credentialCanceled();
                                message(getString(R.string.app_lock_canceled));
                            }
                        });
        var body = new LinearLayout(this);
        body.setId(R.id.app_lock_screen);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        int padding = dp(28);
        body.setPadding(padding, padding, padding, padding);
        body.setBackgroundColor(
                MaterialColors.getColor(body, com.google.android.material.R.attr.colorSurface));
        var icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_lock);
        icon.setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        MaterialColors.getColor(body, androidx.appcompat.R.attr.colorPrimary)));
        body.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        var title = new MaterialTextView(this);
        title.setText(
                ENABLE.equals(operation)
                        ? R.string.app_lock_enable
                        : DISABLE.equals(operation)
                                ? R.string.app_lock_disable
                                : R.string.app_lock_locked);
        title.setTextAppearance(R.style.TextAppearance_Gingersnap_HeadlineLarge_Emphasized);
        title.setGravity(Gravity.CENTER);
        var heading = new LinearLayout.LayoutParams(-1, -2);
        heading.topMargin = dp(24);
        body.addView(title, heading);
        status = new MaterialTextView(this);
        status.setId(R.id.app_lock_status);
        status.setText(
                model.message == null
                        ? getString(R.string.app_lock_auth_description)
                        : model.message);
        status.setGravity(Gravity.CENTER);
        var caption = new LinearLayout.LayoutParams(-1, -2);
        caption.topMargin = dp(16);
        caption.bottomMargin = dp(24);
        body.addView(status, caption);
        unlock = new MaterialButton(this);
        unlock.setId(R.id.app_lock_unlock);
        unlock.setText(R.string.app_lock_authenticate);
        unlock.setOnClickListener(v -> authenticate());
        body.addView(unlock, new LinearLayout.LayoutParams(-2, dp(56)));
        var close =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                this, R.style.ThemeOverlay_Gingersnap_TextButton));
        close.setId(R.id.app_lock_cancel);
        close.setText(R.string.ui_cancel);
        close.setOnClickListener(v -> cancel());
        body.addView(close, new LinearLayout.LayoutParams(-2, dp(48)));
        setContentView(body);
        WindowInsetsLayout.install(getWindow(), body);
        prompt =
                new BiometricPrompt(
                        this,
                        ContextCompat.getMainExecutor(this),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    BiometricPrompt.AuthenticationResult result) {
                                success(AppLockAttempt.Channel.PROMPT);
                            }

                            @Override
                            public void onAuthenticationError(int code, CharSequence text) {
                                if (isDestroyed() || isFinishing()) return;
                                boolean report = model.attempt.error(lock.epoch());
                                if (model.closeRequested && !model.attempt.active()) {
                                    closeSurface();
                                    return;
                                }
                                if (model.backgroundRequested && !model.attempt.active()) {
                                    model.backgroundRequested = false;
                                    render();
                                    moveTaskToBack(true);
                                    return;
                                }
                                if (report) {
                                    if (AppLockRecovery.credentials(code, Build.VERSION.SDK_INT))
                                        credentials();
                                    else message(text);
                                } else render();
                            }

                            @Override
                            public void onAuthenticationFailed() {
                                if (canReportAuthenticationFailure())
                                    message(getString(R.string.app_lock_try_again));
                            }
                        });
        lock.observe(lockObserver);
        lockObserver.run();
        if (model.attempt.canceling()) cancelPrompt();
        render();
        getOnBackPressedDispatcher()
                .addCallback(
                        this,
                        new androidx.activity.OnBackPressedCallback(true) {
                            public void handleOnBackPressed() {
                                cancel();
                            }
                        });
    }

    boolean canReportAuthenticationFailure() {
        return !isFinishing()
                && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                && lock.ownsAuthentication(this)
                && model.attempt.failed(lock.epoch());
    }

    private String purpose() {
        return getString(
                ENABLE.equals(operation)
                        ? R.string.app_lock_enable
                        : DISABLE.equals(operation)
                                ? R.string.app_lock_disable
                                : R.string.app_lock_authenticate);
    }

    private void render() {
        if (unlock != null) unlock.setEnabled(!model.attempt.active());
    }

    private void message(CharSequence text) {
        model.message = text;
        if (status != null) status.setText(text);
        render();
    }

    private void authenticate() {
        if (isFinishing() || isDestroyed() || model.attempt.active()) return;
        model.autoRequested = false;
        if (!lock.deviceSecure()) {
            message(getString(R.string.app_lock_no_credential));
            return;
        }
        int allowed = BiometricManager.Authenticators.BIOMETRIC_STRONG;
        if (Build.VERSION.SDK_INT >= 30)
            allowed |= BiometricManager.Authenticators.DEVICE_CREDENTIAL;
        if (BiometricManager.from(this).canAuthenticate(allowed)
                != BiometricManager.BIOMETRIC_SUCCESS) {
            credentials();
            return;
        }
        if (!model.attempt.begin(AppLockAttempt.Channel.PROMPT, lock.epoch())) return;
        var info =
                new BiometricPrompt.PromptInfo.Builder()
                        .setTitle(purpose())
                        .setSubtitle(getString(R.string.app_lock_auth_description))
                        .setAllowedAuthenticators(allowed);
        if (Build.VERSION.SDK_INT < 30)
            info.setNegativeButtonText(getString(R.string.app_lock_screen_lock));
        message(getString(R.string.app_lock_auth_description));
        try {
            model.promptStartedAt = SystemClock.elapsedRealtime();
            prompt.authenticate(info.build());
        } catch (IllegalStateException e) {
            model.attempt.reset();
            message(getString(R.string.app_lock_unavailable));
        }
    }

    @SuppressWarnings("deprecation")
    private void credentials() {
        if (isFinishing()
                || isDestroyed()
                || !model.attempt.begin(AppLockAttempt.Channel.CREDENTIAL, lock.epoch())) return;
        Intent intent =
                getSystemService(KeyguardManager.class)
                        .createConfirmDeviceCredentialIntent(
                                purpose(), getString(R.string.app_lock_auth_description));
        if (intent == null) {
            model.attempt.reset();
            message(getString(R.string.app_lock_no_credential));
            return;
        }
        message(getString(R.string.app_lock_auth_description));
        try {
            credential.launch(intent);
        } catch (ActivityNotFoundException | IllegalStateException e) {
            model.attempt.reset();
            message(getString(R.string.app_lock_unavailable));
        }
    }

    private void success(AppLockAttempt.Channel channel) {
        if (isFinishing() || isDestroyed()) return;
        if (model.attempt.pending()) {
            if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) complete();
            return;
        }
        // Device-credential completion may precede the return to STARTED. Keep it briefly
        // in memory, then commit only after this exact gate is RESUMED.
        boolean liveOwner = lock.ownsAuthentication(this);
        if (!model.attempt.receive(
                channel, lock.epoch(), SystemClock.elapsedRealtime(), liveOwner)) {
            message(getString(R.string.app_lock_retry_required));
            return;
        }
        if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) complete();
    }

    private void complete() {
        if (!model.attempt.pending() || isFinishing() || isDestroyed()) return;
        boolean valid =
                model.attempt.canCommit(lock.epoch(), SystemClock.elapsedRealtime())
                        && lock.authenticated(this, model.attempt.epoch(), operation);
        model.attempt.reset();
        if (valid) {
            setResult(RESULT_OK);
            lock.releaseAuthentication(this, false);
            finish();
        } else message(getString(R.string.app_lock_retry_required));
    }

    private void closeSurface() {
        lock.releaseAuthentication(this, false);
        finish();
    }

    private void cancel() {
        if (model.closeRequested || model.backgroundRequested) return;
        model.autoRequested = false;
        boolean cancel = model.attempt.cancel();
        if (UNLOCK.equals(operation)) {
            lock.lock();
            if (cancel) {
                model.backgroundRequested = true;
                cancelPrompt();
                render();
            } else moveTaskToBack(true);
        } else if (cancel) {
            model.closeRequested = true;
            cancelPrompt();
            render();
        } else closeSurface();
    }

    @Override
    protected void onPostResume() {
        super.onPostResume();
        if (model == null || isFinishing()) return;
        lockObserver.run();
        if (model.attempt.pending()) complete();
        else if (model.autoRequested) authenticate();
        else render();
    }

    @Override
    protected void onPause() {
        if (isFinishing() && prompt != null && model != null && model.attempt.prompting())
            prompt.cancelAuthentication();
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (model != null && !isChangingConfigurations()) {
            if (model.attempt.pending())
                model.message = getString(R.string.app_lock_retry_required);
            model.attempt.stopped();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        cancellationHandler.removeCallbacks(cancelAgain);
        if (prompt != null
                && !isChangingConfigurations()
                && model != null
                && model.attempt.prompting()) prompt.cancelAuthentication();
        if (lock != null) lock.remove(lockObserver);
        super.onDestroy();
        if (lock != null) lock.releaseAuthentication(this, isChangingConfigurations());
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
}
