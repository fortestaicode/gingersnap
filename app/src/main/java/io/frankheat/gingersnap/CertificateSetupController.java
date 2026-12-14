package io.frankheat.gingersnap;

import android.content.*;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.*;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns the HTTPS setup and failed-certificate dialogs for one activity. */
final class CertificateSetupController {
    private final AppCompatActivity activity;
    private final Session session;
    private final BrowserTabs browserTabs;
    private final ScreenWidgets widgets;
    private final BooleanSupplier canReload;
    private final Consumer<String> message;
    private final ActivityResultLauncher<String> exportCa;
    private AlertDialog caDialog;
    private TextView caStatus;
    private View installSteps;
    private int caCheck;

    CertificateSetupController(
            AppCompatActivity activity,
            Session session,
            BrowserTabs browserTabs,
            ScreenWidgets widgets,
            BooleanSupplier canReload,
            Consumer<String> message) {
        this.activity = activity;
        this.session = session;
        this.browserTabs = browserTabs;
        this.widgets = widgets;
        this.canReload = canReload;
        this.message = message;
        exportCa =
                activity.registerForActivityResult(
                        new ActivityResultContracts.CreateDocument("application/x-x509-ca-cert"),
                        uri -> {
                            if (uri == null) return;
                            session.io.execute(() -> exportCertificate(uri));
                        });
    }

    void dismiss() {
        if (caDialog != null) caDialog.dismiss();
    }

    void showTlsError() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!session.proxyEnabled()) {
            message.accept(activity.getString(R.string.browser_untrusted_certificate));
            return;
        }
        if (caDialog != null) return;
        caDialog =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.ui_untrusted_certificate)
                        .setNeutralButton(R.string.ui_reload, null)
                        .setMessage(R.string.ca_untrusted_instructions)
                        .setPositiveButton(R.string.ui_setup, (d, w) -> showSetup())
                        .setNegativeButton(R.string.ui_close, null)
                        .create();
        showCaDialog(null);
    }

    private void showCaDialog(TextView status) {
        caStatus = status;
        caDialog.setOnDismissListener(
                dialog -> {
                    if (caDialog == dialog) {
                        caDialog = null;
                        caStatus = null;
                        installSteps = null;
                    }
                });
        caDialog.show();
        caDialog.getButton(DialogInterface.BUTTON_NEUTRAL).setVisibility(View.GONE);
        refresh();
    }

    private void exportCertificate(Uri uri) {
        String result;
        try {
            var ca = session.ca;
            if (ca == null)
                throw new IOException(activity.getString(R.string.ui_the_ca_is_not_ready_yet));
            byte[] encoded = ca.encoded();
            var resolver = activity.getContentResolver();
            try (OutputStream stream = resolver.openOutputStream(uri, "wt")) {
                if (stream == null)
                    throw new IOException(activity.getString(R.string.ca_export_failed));
                stream.write(encoded);
            }
            try (InputStream input = resolver.openInputStream(uri)) {
                if (input == null)
                    throw new IOException(activity.getString(R.string.ca_export_failed));
                byte[] saved = new byte[encoded.length];
                new DataInputStream(input).readFully(saved);
                if (input.read() != -1 || !Arrays.equals(encoded, saved))
                    throw new IOException(activity.getString(R.string.ca_export_failed));
            }
            result =
                    activity.getString(
                            R.string
                                    .ui_ca_saved_install_it_as_a_ca_certificate_in_android_settings);
        } catch (Exception e) {
            String detail = e.getMessage();
            result =
                    activity.getString(R.string.ui_export)
                            + (e instanceof EOFException || detail == null
                                    ? activity.getString(R.string.ca_export_failed)
                                    : detail);
        }
        String notice = result;
        activity.runOnUiThread(
                () -> {
                    if (!activity.isDestroyed() && !activity.isFinishing()) message.accept(notice);
                });
    }

    private int certificateStatus(Throwable failure) {
        if (failure instanceof java.security.cert.CertificateExpiredException)
            return R.string.ca_expired;
        if (failure != null) return R.string.ca_check_failed;
        try {
            var store = java.security.KeyStore.getInstance("AndroidCAStore");
            store.load(null);
            return session.ca.installedIn(store) ? R.string.ca_installed : R.string.ca_missing;
        } catch (java.security.cert.CertificateExpiredException expired) {
            return R.string.ca_expired;
        } catch (Exception unavailable) {
            return R.string.ca_check_failed;
        }
    }

    void refresh() {
        var dialog = caDialog;
        if (dialog == null || !dialog.isShowing()) return;
        int check = ++caCheck;
        var tab = browserTabs.active();
        long revision = tab == null ? -1 : tab.documentRevision;
        session.ready
                .handleAsync((ignored, failure) -> certificateStatus(failure), session.io)
                .thenAccept(
                        result ->
                                activity.runOnUiThread(
                                        () -> {
                                            if (check != caCheck
                                                    || caDialog != dialog
                                                    || !dialog.isShowing()
                                                    || activity.isDestroyed()
                                                    || activity.isFinishing()) return;
                                            renderCertificateStatus(dialog, result, tab, revision);
                                        }));
    }

    private boolean canRetryCertificate(BrowserTabs.Tab tab, long revision) {
        return tab != null
                && tab == browserTabs.active()
                && tab.documentRevision == revision
                && tab.certificateFailure
                && tab.failed
                && !tab.loading;
    }

    private void renderCertificateStatus(
            AlertDialog dialog, int result, BrowserTabs.Tab tab, long revision) {
        boolean installed = result == R.string.ca_installed;
        if (caStatus != null) {
            caStatus.setText(result);
            installSteps.setVisibility(installed ? View.GONE : View.VISIBLE);
        } else {
            dialog.setTitle(installed ? R.string.ca_installed : R.string.ui_untrusted_certificate);
            dialog.setMessage(
                    activity.getString(
                            installed
                                    ? R.string.ca_installed_retry
                                    : R.string.ca_untrusted_instructions));
        }
        var retry = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
        if (retry == null) return;
        retry.setVisibility(
                installed && canRetryCertificate(tab, revision) ? View.VISIBLE : View.GONE);
        retry.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    if (installed && canReload.getAsBoolean() && canRetryCertificate(tab, revision))
                        browserTabs.reload();
                });
    }

    void showSetup() {
        dismiss();
        LinearLayout content = widgets.column(24);
        content.addView(
                widgets.text(activity.getString(R.string.ui_https_on_your_device), 24, true));
        widgets.gap(content, 8);
        var status = widgets.text(activity.getString(R.string.ca_checking), 15, true);
        content.addView(status);
        widgets.gap(content, 12);
        var steps = widgets.column(0);
        installSteps = steps;
        steps.setVisibility(View.GONE);
        content.addView(steps, new LinearLayout.LayoutParams(-1, -2));
        steps.addView(
                widgets.text(activity.getString(R.string.ca_installation_explanation), 15, false));
        widgets.gap(steps, 16);
        steps.addView(widgets.text(activity.getString(R.string.ui_ca_install_steps), 14, false));
        widgets.gap(steps, 12);
        content.addView(
                widgets.button(
                        activity.getString(R.string.ui_export_ca_certificate),
                        false,
                        () -> {
                            if (session.ca == null) {
                                message.accept(
                                        activity.getString(
                                                R.string
                                                        .ui_preparing_certificate_try_again_in_a_few_seconds));
                                return;
                            }
                            exportCa.launch("gingersnap-ca.crt");
                        }));
        content.addView(
                widgets.button(
                        activity.getString(R.string.ui_open_android_settings),
                        true,
                        () -> {
                            try {
                                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
                            } catch (ActivityNotFoundException e) {
                                message.accept(activity.getString(R.string.ui_unavailable));
                            }
                        }));
        widgets.gap(content, 12);
        content.addView(
                widgets.text(activity.getString(R.string.ui_sha_256_fingerprint), 12, true));
        String fingerprint;
        try {
            fingerprint =
                    session.ca == null
                            ? activity.getString(R.string.ui_preparing_ca)
                            : session.ca.fingerprint();
        } catch (Exception e) {
            fingerprint = activity.getString(R.string.ui_unavailable);
        }
        var fingerprintView = widgets.text(fingerprint, 12, false);
        fingerprintView.setTypeface(
                AppFonts.load(activity, new AppSettings(activity).editorFont().resource));
        fingerprintView.setTextIsSelectable(true);
        content.addView(fingerprintView);
        widgets.gap(content, 12);
        content.addView(
                widgets.text(
                        activity.getString(
                                R.string
                                        .ui_data_stays_on_your_device_history_may_include_cookies_tokens_and_),
                        12,
                        false));
        caDialog =
                new MaterialAlertDialogBuilder(activity)
                        .setNeutralButton(R.string.ui_reload, null)
                        .setView(widgets.scroll(content))
                        .setPositiveButton(activity.getString(R.string.ui_got_it), null)
                        .create();
        showCaDialog(status);
    }
}
