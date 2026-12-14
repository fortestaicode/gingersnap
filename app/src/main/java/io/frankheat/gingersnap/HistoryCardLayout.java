package io.frankheat.gingersnap;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import java.net.URI;
import java.util.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Display preferences only; never alters stored exchanges. */
final class HistoryCardLayout {
    enum Field {
        ID(R.string.history_field_id, true),
        DATE(R.string.history_field_date, true),
        HOST(R.string.history_field_host, true),
        METHOD(R.string.history_field_method, true),
        PATH(R.string.history_field_path, true),
        QUERY(R.string.history_field_query, true),
        STATUS(R.string.history_field_status, true),
        EXTENSION(R.string.history_field_extension, false),
        RESPONSE_LENGTH(R.string.history_field_response_length, true),
        RESPONSE_TIME(R.string.history_field_response_time, true),
        SOURCE(R.string.history_field_source, true);
        final int label;
        final boolean enabled;

        Field(int label, boolean enabled) {
            this.label = label;
            this.enabled = enabled;
        }
    }

    static EnumSet<Field> defaults() {
        EnumSet<Field> fields = EnumSet.noneOf(Field.class);
        for (Field field : Field.values()) if (field.enabled) fields.add(field);
        return fields;
    }

    static String path(URI uri, Set<Field> fields) {
        String path =
                fields.contains(Field.PATH)
                        ? (uri.getRawPath() == null || uri.getRawPath().isEmpty()
                                ? "/"
                                : uri.getRawPath())
                        : "";
        return path
                + (fields.contains(Field.QUERY)
                                && uri.getRawQuery() != null
                                && !uri.getRawQuery().isEmpty()
                        ? "?" + uri.getRawQuery()
                        : "");
    }

    static String extension(URI uri) {
        String path = uri.getPath();
        if (path == null) return "";
        String file = path.substring(path.lastIndexOf('/') + 1);
        int dot = file.lastIndexOf('.');
        return dot > 0 && dot < file.length() - 1
                ? file.substring(dot + 1).toLowerCase(Locale.ROOT)
                : "";
    }

    static CharSequence header(Context context, Exchange exchange, Set<Field> fields) {
        boolean method = fields.contains(Field.METHOD),
                host = fields.contains(Field.HOST),
                status = fields.contains(Field.STATUS);
        Integer code = exchange.response() == null ? null : exchange.response().status();
        if (method && host && status)
            return TrafficHighlighter.summary(
                    context,
                    exchange.request().method(),
                    exchange.request().uri().getHost(),
                    code,
                    exchange.state());
        SpannableStringBuilder text = new SpannableStringBuilder();
        boolean highlight =
                new AppSettings(context).messageTheme() != AppSettings.MessageTheme.PLAIN;
        if (method) {
            text.append(exchange.request().method());
            if (highlight)
                text.setSpan(
                        new ForegroundColorSpan(
                                com.google.android.material.color.MaterialColors.getColor(
                                        context, androidx.appcompat.R.attr.colorPrimary, 0)),
                        0,
                        text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (host) {
            if (text.length() > 0) text.append("   ");
            text.append(exchange.request().uri().getHost());
        }
        if (status) {
            if (text.length() > 0) text.append("   ·   ");
            int start = text.length();
            text.append(code == null ? exchange.state() : code.toString());
            if (highlight && (code != null && code >= 400 || exchange.state().equals("Error")))
                text.setSpan(
                        new ForegroundColorSpan(
                                com.google.android.material.color.MaterialColors.getColor(
                                        context, androidx.appcompat.R.attr.colorError, 0)),
                        start,
                        text.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }
}
