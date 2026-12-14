package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.Configuration;
import android.os.*;
import android.text.*;
import android.text.style.*;
import android.view.View;
import android.widget.TextView;
import com.google.android.material.color.MaterialColors;
import java.util.*;
import java.util.concurrent.*;

/** Native spans only: no HTML renderer, text replacement, transport mutation, or selection changes. */
public final class TrafficHighlighter {
    private static final ThreadPoolExecutor PARSER =
            (ThreadPoolExecutor)
                    Executors.newFixedThreadPool(
                            2,
                            r -> {
                                Thread t = new Thread(r, "gingersnap-syntax");
                                t.setDaemon(true);
                                return t;
                            });

    public static final class SyntaxColor extends ForegroundColorSpan implements NoCopySpan {
        public SyntaxColor(int color) {
            super(color);
        }
    }

    public static void attach(TextView view) {
        if (view.getTag(R.id.traffic_highlighter) == null)
            view.setTag(R.id.traffic_highlighter, new Binding(view));
    }

    public static CharSequence summary(
            Context context, String method, String host, Integer code, String state) {
        SpannableString value =
                new SpannableString(
                        method + "   " + host + "   ·   " + (code == null ? state : code));
        AppSettings.MessageTheme theme = new AppSettings(context).messageTheme();
        if (theme == AppSettings.MessageTheme.PLAIN) return value;
        int primary =
                MaterialColors.getColor(
                        context, androidx.appcompat.R.attr.colorPrimary, "Material theme required");
        int error =
                MaterialColors.getColor(
                        context, androidx.appcompat.R.attr.colorError, "Material theme required");
        value.setSpan(
                new ForegroundColorSpan(primary),
                0,
                method.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = value.toString().lastIndexOf("   ·   ") + 7;
        if ((code != null && code >= 400 || "Error".equals(state)) && start < value.length())
            value.setSpan(
                    new ForegroundColorSpan(error),
                    start,
                    value.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return value;
    }

    private static final class Binding implements TextWatcher, View.OnAttachStateChangeListener {
        final TextView view;
        final Palette palette;
        final Handler main = new Handler(Looper.getMainLooper());
        final AppSettings.MessageTheme theme;
        long generation;
        Future<?> job;
        final Runnable parse = this::parse;

        Binding(TextView view) {
            this.view = view;
            theme = new AppSettings(view.getContext()).messageTheme();
            palette = new Palette(view.getContext(), theme);
            view.addTextChangedListener(this);
            view.addOnAttachStateChangeListener(this);
            view.setTextColor(palette.foreground);
            view.setHighlightColor((palette.foreground & 0x00ffffff) | 0x40000000);
            view.setFontFeatureSettings("'liga' off, 'calt' off");
            // Use the theme's matching background instead of blending syntax colors into a Material
            // tint.
            if (view instanceof android.widget.EditText) {
                android.view.ViewParent parent = view.getParent();
                while (parent instanceof View
                        && !(parent
                                instanceof com.google.android.material.textfield.TextInputLayout))
                    parent = parent.getParent();
                if (parent instanceof com.google.android.material.textfield.TextInputLayout box)
                    box.setBoxBackgroundColor(palette.background);
            } else {
                view.setBackgroundColor(palette.background);
                int padding = Math.round(12 * view.getResources().getDisplayMetrics().density);
                view.setPadding(padding, padding, padding, padding);
            }
            if (!(view.getText() instanceof Spannable))
                view.setText(view.getText(), TextView.BufferType.SPANNABLE);
            changed();
        }

        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        public void onTextChanged(CharSequence s, int start, int before, int count) {}

        public void afterTextChanged(Editable text) {
            changed();
        }

        void changed() {
            generation++;
            main.removeCallbacks(parse);
            cancelJob();
            // Paint the visible beginning in the same frame as setText; large messages
            // still receive their complete analysis on the bounded background executor.
            CharSequence value = view.getText();
            int limit = Math.min(value.length(), 8192);
            if (value instanceof Spannable spans) {
                List<HttpSyntax.Token> tokens =
                        theme == AppSettings.MessageTheme.PLAIN
                                ? List.of()
                                : HttpSyntax.tokenize(value.subSequence(0, limit).toString());
                apply(spans, tokens, limit);
            }
            if (value.length() > limit) main.postDelayed(parse, 100);
        }

        private void apply(Spannable spans, List<HttpSyntax.Token> tokens, int limit) {
            for (SyntaxColor span : spans.getSpans(0, limit, SyntaxColor.class))
                spans.removeSpan(span);
            for (HttpSyntax.Token token : tokens) {
                if (token.end() > spans.length()) continue;
                int color = palette.color(token.kind());
                if (color != palette.foreground)
                    spans.setSpan(
                            new SyntaxColor(color),
                            token.start(),
                            token.end(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        void parse() {
            long revision = generation;
            CharSequence current = view.getText();
            String snapshot =
                    current.subSequence(0, Math.min(current.length(), HttpSyntax.MAX_CHARS))
                            .toString();
            job =
                    PARSER.submit(
                            () -> {
                                if (Thread.currentThread().isInterrupted()) return;
                                List<HttpSyntax.Token> tokens =
                                        theme == AppSettings.MessageTheme.PLAIN
                                                ? List.of()
                                                : HttpSyntax.tokenize(snapshot);
                                if (Thread.currentThread().isInterrupted()) return;
                                main.post(
                                        () -> {
                                            if (revision != generation) return;
                                            CharSequence value = view.getText();
                                            if (!(value instanceof Spannable spans)) return;
                                            apply(spans, tokens, spans.length());
                                        });
                            });
        }

        public void onViewAttachedToWindow(View v) {
            changed();
        }

        private void cancelJob() {
            if (job != null) {
                job.cancel(true);
                PARSER.remove((Runnable) job);
                job = null;
            }
        }

        public void onViewDetachedFromWindow(View v) {
            generation++;
            main.removeCallbacks(parse);
            cancelJob();
        }
    }

    private static final class Palette {
        final int foreground, background;
        final HttpTheme colors;

        Palette(Context context, AppSettings.MessageTheme theme) {
            boolean dark =
                    (context.getResources().getConfiguration().uiMode
                                    & Configuration.UI_MODE_NIGHT_MASK)
                            == Configuration.UI_MODE_NIGHT_YES;
            colors = new HttpTheme(dark);
            foreground =
                    theme == AppSettings.MessageTheme.PLAIN
                            ? MaterialColors.getColor(
                                    context,
                                    com.google.android.material.R.attr.colorOnSurface,
                                    "Material theme required")
                            : colors.foreground;
            background =
                    theme == AppSettings.MessageTheme.PLAIN
                            ? MaterialColors.getColor(
                                    context,
                                    com.google.android.material.R.attr.colorSurfaceContainerLow,
                                    "Material theme required")
                            : colors.background;
        }

        int color(HttpSyntax.Kind kind) {
            return colors.color(kind);
        }
    }
}
