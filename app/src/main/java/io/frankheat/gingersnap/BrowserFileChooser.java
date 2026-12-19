package io.frankheat.gingersnap;

import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient.FileChooserParams;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import io.frankheat.gingersnap.BrowserTabs.Tab;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One system picker per Activity. Only the originating live document owns the callback. */
final class BrowserFileChooser {
    private static final String STATE = "browser.fileChooser";
    private final AppCompatActivity activity;
    private final Predicate<Tab> available;
    private final Consumer<String> message;
    private final ActivityResultLauncher<Intent> launcher;
    private final AppLock lock;

    private record Request(Tab tab, boolean multiple, long revision, long epoch) {}

    // Keep the launch occupied until its result arrives, even after cancellation or recreation.
    // Never save a tab, callback or URI.
    private boolean launched;
    private Request pending;

    BrowserFileChooser(
            AppCompatActivity activity, Predicate<Tab> available, Consumer<String> message) {
        this.activity = activity;
        this.available = available;
        this.message = message;
        lock = AppLock.get(activity);
        var state = activity.getSavedStateRegistry();
        Bundle saved = state.consumeRestoredStateForKey(STATE);
        launched = saved != null && saved.getBoolean(STATE);
        state.registerSavedStateProvider(
                STATE,
                () -> {
                    Bundle bundle = new Bundle();
                    bundle.putBoolean(STATE, launched);
                    return bundle;
                });
        launcher =
                activity.registerForActivityResult(
                        new ActivityResultContracts.StartActivityForResult(), this::result);
    }

    boolean show(Tab tab, ValueCallback<Uri[]> callback, FileChooserParams params) {
        boolean multiple = params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
        if (launched
                || pending != null
                || (!multiple && params.getMode() != FileChooserParams.MODE_OPEN)
                || !available.test(tab)
                || lock.locked()
                || !tab.view.hasWindowFocus()
                || !tab.view.isShown()
                || tab.failed
                || tab.committedRevision != tab.documentRevision) return false;

        Intent intent = documents(params.getAcceptTypes(), multiple);
        try {
            // Do not let an arbitrary activity nominate URIs readable by Gingersnap.
            var resolved =
                    activity.getPackageManager()
                            .resolveActivity(
                                    intent,
                                    PackageManager.MATCH_DEFAULT_ONLY
                                            | PackageManager.MATCH_SYSTEM_ONLY);
            if (resolved == null || "android".equals(resolved.activityInfo.packageName))
                throw new ActivityNotFoundException();
            intent.setClassName(resolved.activityInfo.packageName, resolved.activityInfo.name);
            launched = true;
            pending = new Request(tab, multiple, tab.documentRevision, lock.epoch());
            tab.fileChoice = callback;
            launcher.launch(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException | IllegalStateException e) {
            launched = false;
            pending = null;
            tab.fileChoice = null;
            message.accept(activity.getString(R.string.browser_file_picker_unavailable));
            return false;
        }
    }

    private void result(ActivityResult result) {
        if (!launched) return;
        Request request = pending;
        launched = false;
        if (request == null) return;
        if (result.getResultCode() != Activity.RESULT_OK || !current(request)) {
            pending = null;
            request.tab.finishFileChoice(null);
            return;
        }

        // Document provider and grant checks cross process boundaries for each selection.
        CompletableFuture.supplyAsync(
                        () -> selection(activity, result.getData(), request.multiple),
                        Session.get(activity).io)
                .whenCompleteAsync(
                        (files, error) -> deliver(request, files),
                        ContextCompat.getMainExecutor(activity));
    }

    private void deliver(Request request, Uri[] files) {
        pending = null;
        boolean valid = current(request);
        request.tab.finishFileChoice(valid ? files : null);
        if (valid && files == null)
            message.accept(activity.getString(R.string.browser_file_unavailable));
    }

    private boolean current(Request request) {
        return request.tab.fileChoice != null
                && request.revision == request.tab.documentRevision
                && available.test(request.tab)
                && !lock.locked()
                && lock.epoch() == request.epoch;
    }

    static Intent documents(String[] accept, boolean multiple) {
        var types = new LinkedHashSet<String>();
        // The page controls accept. Fall back to an unrestricted filter before the intent
        // can grow into a large Binder transaction.
        int remaining = 8192;
        for (String group : accept) {
            remaining -= group.length();
            if (remaining < 0) {
                types.clear();
                break;
            }
            for (String token : group.split(",")) {
                String type = token.trim().toLowerCase(Locale.ROOT);
                if (type.startsWith("."))
                    type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(type.substring(1));
                if (type != null && type.indexOf('/') > 0 && !type.endsWith("/")) types.add(type);
            }
        }
        Intent intent =
                new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(types.size() == 1 ? types.iterator().next() : "*/*")
                        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        if (types.size() > 1 && !types.contains("*/*"))
            intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
        return intent;
    }

    static Uri[] selection(Context context, Intent data, boolean multiple) {
        if (data == null
                || (data.getFlags() & Intent.FLAG_GRANT_PREFIX_URI_PERMISSION) != 0
                || (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) return null;
        ClipData clip = data.getClipData();
        if (clip != null && data.getData() != null) return null;
        int count = clip == null ? 1 : clip.getItemCount();
        if (count == 0 || (!multiple && count != 1)) return null;
        Uri[] files = new Uri[count];
        for (int i = 0; i < count; i++) {
            Uri uri = clip == null ? data.getData() : clip.getItemAt(i).getUri();
            if (uri == null
                    || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                    || DocumentsContract.isTreeUri(uri)
                    || !DocumentsContract.isDocumentUri(context, uri)
                    || context.checkUriPermission(
                                    uri,
                                    Process.myPid(),
                                    Process.myUid(),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            != PackageManager.PERMISSION_GRANTED) return null;
            files[i] = uri;
        }
        return files;
    }
}
