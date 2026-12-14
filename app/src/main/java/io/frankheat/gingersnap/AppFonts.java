package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Typeface;
import androidx.core.content.res.ResourcesCompat;

/** Bundled Google Fonts: no network, provider or extra account is needed at runtime. */
final class AppFonts {
    private AppFonts() {}

    static Typeface load(Context context, int resource) {
        return ResourcesCompat.getFont(context, resource);
    }

    static Typeface editor(Context context) {
        var settings = new AppSettings(context);
        return editor(context, settings.editorFont(), settings.editorWeight());
    }

    static Typeface editor(
            Context context, AppSettings.EditorFont family, AppSettings.EditorWeight weight) {
        if (weight == AppSettings.EditorWeight.REGULAR) return load(context, family.resource);
        if (family == AppSettings.EditorFont.IBM_PLEX_MONO)
            return load(
                    context,
                    weight == AppSettings.EditorWeight.MEDIUM
                            ? R.font.ibmplexmono_medium
                            : R.font.ibmplexmono_bold);
        return androidx.core.graphics.TypefaceCompat.create(
                context, load(context, family.resource), weight.weight, false);
    }
}
