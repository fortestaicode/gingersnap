package io.frankheat.gingersnap;

import android.content.Context;
import android.util.Base64;
import java.io.IOException;

/** Only the two selected bundled fonts enter the offline preview; no font URLs are fetched. */
final class NotesPreviewFonts {
    private NotesPreviewFonts() {}

    static int ui(AppSettings.UiFont font) {
        return switch (font) {
            case ROBOTO -> R.font.roboto;
            case INTER -> R.font.inter;
            case MANROPE -> R.font.manrope;
        };
    }

    static int editor(AppSettings.EditorFont font, AppSettings.EditorWeight weight) {
        return switch (font) {
            case ROBOTO_MONO -> R.font.robotomono;
            case JETBRAINS_MONO -> R.font.jetbrainsmono;
            case IBM_PLEX_MONO ->
                    switch (weight) {
                        case REGULAR -> R.font.ibmplexmono;
                        case MEDIUM -> R.font.ibmplexmono_medium;
                        case BOLD -> R.font.ibmplexmono_bold;
                    };
        };
    }

    static String read(Context context, int resource) throws IOException {
        try (var input = context.getResources().openRawResource(resource)) {
            var bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1; ) bytes.write(buffer, 0, count);
            return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
        }
    }
}
