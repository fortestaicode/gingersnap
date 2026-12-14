package io.frankheat.gingersnap;

import android.content.*;
import android.os.*;
import android.webkit.MimeTypeMap;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.URI;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Shares the original image bytes through a narrowly scoped, read-only clipboard URI. */
final class BrowserImageClipboard {
    private static final ThreadPoolExecutor IO =
            new ThreadPoolExecutor(
                    1,
                    1,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(2),
                    r -> {
                        Thread t = new Thread(r, "gingersnap-image-copy");
                        t.setDaemon(true);
                        return t;
                    });

    static {
        IO.allowCoreThreadTimeOut(true);
    }

    static void copy(
            Context context,
            String address,
            String agent,
            String cookie,
            String referer,
            Consumer<String> message) {
        Context app = context.getApplicationContext();
        Session session = Session.get(app);
        String owner = session.projectId();
        boolean capture = session.proxyEnabled();
        Handler main = new Handler(Looper.getMainLooper());
        try {
            IO.execute(
                    () -> {
                        File file = null;
                        try {
                            if (owner.isEmpty())
                                throw new IOException("Open a project before copying an image");
                            Response response = null;
                            var cached =
                                    capture
                                            ? session.browserResource(owner, address)
                                                    .get(15, TimeUnit.SECONDS)
                                            : null;
                            if (DownloadController.completeCapture(cached))
                                response = cached.response();
                            if (response == null)
                                response =
                                        fetch(
                                                session, owner, address, agent, cookie, referer,
                                                capture);
                            if (response.status() < 200 || response.status() >= 300)
                                throw new IOException(
                                        "Image request failed: HTTP " + response.status());
                            String mime =
                                    header(response.headers(), "Content-Type")
                                            .split(";", 2)[0]
                                            .trim()
                                            .toLowerCase(Locale.ROOT);
                            if (!mime.startsWith("image/"))
                                throw new IOException("The response is not an image");
                            byte[] bytes =
                                    BodyContent.decode(
                                            response.content(), response.headers(), MAX_BODY);
                            if (bytes.length == 0) throw new IOException("The image is empty");
                            String extension =
                                    MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                            if (extension == null)
                                throw new IOException("This image format cannot be copied");
                            File directory = new File(app.getCacheDir(), "clipboard_images");
                            if (!directory.isDirectory() && !directory.mkdirs())
                                throw new IOException("Cannot create image clipboard storage");
                            file = new File(directory, UUID.randomUUID() + "." + extension);
                            Files.write(file.toPath(), bytes);
                            android.net.Uri uri =
                                    FileProvider.getUriForFile(
                                            app, BuildConfig.APPLICATION_ID + ".clipboard", file);
                            File prepared = file;
                            main.post(
                                    () -> {
                                        if (!owner.equals(session.projectId())) {
                                            prepared.delete();
                                            return;
                                        }
                                        try {
                                            app.getSystemService(ClipboardManager.class)
                                                    .setPrimaryClip(
                                                            ClipData.newUri(
                                                                    app.getContentResolver(),
                                                                    "Image",
                                                                    uri));
                                            if (Build.VERSION.SDK_INT < 33)
                                                message.accept("Image copied");
                                        } catch (Exception error) {
                                            prepared.delete();
                                            message.accept(
                                                    "Cannot copy image: " + error.getMessage());
                                        }
                                    });
                            prune(directory, file);
                        } catch (Exception error) {
                            if (file != null) file.delete();
                            String detail =
                                    error.getMessage() == null
                                            ? error.getClass().getSimpleName()
                                            : error.getMessage();
                            main.post(() -> message.accept("Cannot copy image: " + detail));
                        }
                    });
        } catch (RejectedExecutionException busy) {
            message.accept("An image is already being copied. Try again shortly.");
        }
    }

    private static Response fetch(
            Session session,
            String owner,
            String address,
            String agent,
            String cookie,
            String referer,
            boolean capture)
            throws Exception {
        URI destination = uri(address);
        Set<URI> visited = new HashSet<>();
        String authorizationCookie = cookie, referrer = referrer(referer, destination);
        try (HttpTransport transport = new HttpTransport()) {
            for (int redirect = 0; redirect <= 10; redirect++) {
                if (!owner.equals(session.projectId()))
                    throw new IOException("The project has changed");
                if (!visited.add(destination)) throw new IOException("Image redirect loop");
                List<Header> headers = new ArrayList<>();
                headers.add(new Header("Accept", "image/*"));
                headers.add(new Header("Accept-Encoding", "identity"));
                if (agent != null && !agent.isBlank()) headers.add(new Header("User-Agent", agent));
                if (authorizationCookie != null && !authorizationCookie.isBlank())
                    headers.add(new Header("Cookie", authorizationCookie));
                if (referrer != null && !referrer.isBlank())
                    headers.add(new Header("Referer", referrer));
                Request request =
                        new Request("GET", destination, List.copyOf(headers), new byte[0]);
                String id = UUID.randomUUID().toString();
                long started = System.currentTimeMillis();
                if (capture)
                    session.downloadCapture(
                            owner,
                            new ProxyEngine.Exchange(
                                    id, started, "Browser", request, null, "In progress", 0, ""));
                Response response;
                try {
                    response =
                            transport.executeDownload(
                                    request,
                                    (received, total) -> {
                                        if (received > MAX_BODY || total > MAX_BODY)
                                            throw new IOException("Image exceeds the 8 MiB limit");
                                    });
                    if (capture)
                        session.downloadCapture(
                                owner,
                                new ProxyEngine.Exchange(
                                        id,
                                        started,
                                        "Browser",
                                        NettyMessages.normalized(request, response.protocol()),
                                        response,
                                        "Completed",
                                        System.currentTimeMillis() - started,
                                        ""));
                } catch (Exception error) {
                    if (capture)
                        session.downloadCapture(
                                owner,
                                new ProxyEngine.Exchange(
                                        id,
                                        started,
                                        "Browser",
                                        HttpTransport.sentOnFailure(request, error),
                                        HttpTransport.partialResponse(error),
                                        "Error",
                                        System.currentTimeMillis() - started,
                                        error.getMessage()));
                    throw error;
                }
                if (Set.of(301, 302, 303, 307, 308).contains(response.status())
                        && !header(response.headers(), "Location").isBlank()) {
                    URI next =
                            uri(
                                    destination
                                            .resolve(header(response.headers(), "Location"))
                                            .toString());
                    if (!sameOrigin(destination, next)) {
                        authorizationCookie = "";
                        referrer = "";
                    }
                    destination = next;
                    continue;
                }
                return response;
            }
        }
        throw new IOException("Too many image redirects");
    }

    private static String referrer(String address, URI target) {
        try {
            URI page = uri(address);
            if (page.getScheme().equalsIgnoreCase("https")
                    && !target.getScheme().equalsIgnoreCase("https")) return "";
            return sameOrigin(page, target)
                    ? address.split("#", 2)[0]
                    : new URI(
                                    page.getScheme(),
                                    null,
                                    page.getHost(),
                                    page.getPort(),
                                    "/",
                                    null,
                                    null)
                            .toString();
        } catch (Exception invalid) {
            return "";
        }
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        return uri.getPort() < 0
                ? (uri.getScheme().equalsIgnoreCase("https") ? 443 : 80)
                : uri.getPort();
    }

    private static void prune(File directory, File keep) {
        File[] files = directory.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = 0; i < files.length; i++)
            if (!files[i].equals(keep)
                    && (i >= 8
                            || files[i].lastModified()
                                    < System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)))
                files[i].delete();
    }
}
