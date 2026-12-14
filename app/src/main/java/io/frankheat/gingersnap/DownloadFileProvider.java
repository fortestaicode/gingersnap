package io.frankheat.gingersnap;

import android.net.Uri;

public final class DownloadFileProvider extends androidx.core.content.FileProvider {
    @Override
    public String getType(Uri uri) {
        try {
            String name = uri.getLastPathSegment();
            if (name != null && name.endsWith(".download")) {
                String id = name.substring(0, name.length() - 9);
                java.util.UUID.fromString(id);
                var item = DownloadController.get(getContext()).store.get(id);
                if (item != null) return item.mime();
            }
        } catch (Exception ignored) {
        }
        return super.getType(uri);
    }
}
