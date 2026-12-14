package io.frankheat.gingersnap;

import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.webkit.UserAgentMetadata;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;
import java.util.Objects;

/** Native WebView display behavior; the page markup and viewport declaration stay intact. */
final class BrowserDisplayMode {
    private final WebView view;
    private final WebSettings settings;
    private final String mobileAgent, desktopAgent;
    private final UserAgentMetadata mobileMetadata;
    private boolean desktopMetadataApplied;

    BrowserDisplayMode(WebView view) {
        this.view = view;
        settings = view.getSettings();
        mobileAgent = settings.getUserAgentString();
        desktopAgent =
                mobileAgent
                        .replaceFirst("\\([^)]*\\)", "(X11; Linux x86_64)")
                        .replace(" Mobile", "")
                        .replace(" Version/4.0", "");
        mobileMetadata =
                WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
                        ? WebSettingsCompat.getUserAgentMetadata(settings)
                        : null;
    }

    void apply(boolean desktop, String customAgent) {
        String agent = desktop ? desktopAgent : customAgent.isEmpty() ? mobileAgent : customAgent;
        settings.setUseWideViewPort(desktop);
        settings.setLoadWithOverviewMode(desktop);
        settings.setBuiltInZoomControls(desktop);
        settings.setDisplayZoomControls(false);
        if (!Objects.equals(settings.getUserAgentString(), agent))
            settings.setUserAgentString(agent);
        if (mobileMetadata != null
                && WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            if (desktop) {
                var builder =
                        new UserAgentMetadata.Builder(mobileMetadata)
                                .setMobile(false)
                                .setPlatform("Linux")
                                .setPlatformVersion("")
                                .setModel("")
                                .setArchitecture("x86")
                                .setBitness(64)
                                .setWow64(false);
                WebSettingsCompat.setUserAgentMetadata(settings, builder.build());
                desktopMetadataApplied = true;
            } else if (desktopMetadataApplied) {
                WebSettingsCompat.setUserAgentMetadata(settings, mobileMetadata);
                desktopMetadataApplied = false;
            }
        }
    }

    /** Wait for the committed frame: reload can restore its previous scale after onPageFinished. */
    void prepareFrame(
            boolean desktop, java.util.function.BooleanSupplier current, Runnable fitted) {
        view.postVisualStateCallback(
                0,
                new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        view.postOnAnimation(
                                () -> {
                                    if (!current.getAsBoolean()) return;
                                    view.evaluateJavascript(
                                            "(function(){if(document.readyState!=='complete')return null;var d=document.documentElement,v=window.visualViewport;if(!d||!v)return 1;return "
                                                    + (desktop
                                                            ? "v.width/Math.max(window.innerWidth,d.clientWidth,d.scrollWidth)"
                                                            : "1")
                                                    + ";})()",
                                            value -> {
                                                if (!current.getAsBoolean()
                                                        || value == null
                                                        || value.equals("null")) return;
                                                try {
                                                    float factor = Float.parseFloat(value);
                                                    if (!Float.isFinite(factor) || factor <= 0)
                                                        return;
                                                    if (factor < .98f)
                                                        view.zoomBy(Math.max(.01f, factor));
                                                    view.postVisualStateCallback(
                                                            0,
                                                            new WebView.VisualStateCallback() {
                                                                @Override
                                                                public void onComplete(long id) {
                                                                    view.postOnAnimation(
                                                                            () -> {
                                                                                if (current
                                                                                        .getAsBoolean())
                                                                                    fitted.run();
                                                                            });
                                                                }
                                                            });
                                                } catch (NumberFormatException ignored) {
                                                    /* Non-HTML documents retain their normal scale. */
                                                }
                                            });
                                });
                    }
                });
    }
}
