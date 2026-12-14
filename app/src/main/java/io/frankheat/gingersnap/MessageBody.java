package io.frankheat.gingersnap;

import java.io.*;
import java.lang.ref.*;
import java.util.*;

/** Immutable captured bytes: small bodies stay in memory, larger captures spill to private files. */
public final class MessageBody {
    static final int MEMORY_LIMIT = 256 * 1024;
    private static volatile File directory;
    private static final ReferenceQueue<MessageBody> queue = new ReferenceQueue<>();
    private static final Set<Lease> leases = Collections.synchronizedSet(new HashSet<>());

    private static final class Lease extends PhantomReference<MessageBody> {
        final RandomAccessFile reader;
        volatile File temporary;

        Lease(MessageBody owner, RandomAccessFile reader, File temporary) {
            super(owner, queue);
            this.reader = reader;
            this.temporary = temporary;
        }

        void release() {
            try {
                reader.close();
            } catch (IOException ignored) {
            }
            if (temporary != null) temporary.delete();
            clear();
            leases.remove(this);
        }
    }

    static {
        Thread cleanup =
                new Thread(
                        () -> {
                            while (true)
                                try {
                                    ((Lease) queue.remove()).release();
                                } catch (InterruptedException ignored) {
                                }
                        },
                        "gingersnap-body-cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    static synchronized void configure(File root) throws IOException {
        if (directory != null && directory.equals(root)) return;
        if (!root.isDirectory() && !root.mkdirs())
            throw new IOException("Cannot create capture storage");
        File[] stale = root.listFiles((dir, name) -> name.startsWith("gingersnap-body-"));
        if (stale != null) for (File file : stale) if (file.isFile()) file.delete();
        directory = root;
    }

    // FileChannel closes its shared descriptor when a formatting task is interrupted.
    // Positional reads use a synchronized RandomAccessFile so canceling one reader cannot
    // invalidate others.
    private final String omission;
    private MessageBody retained;

    String omission() {
        return omission;
    }

    boolean storageOmitted() {
        return omission.equals("Body not captured: insufficient device storage.");
    }

    static MessageBody omitted() {
        return new MessageBody(new byte[0], "Body not captured: insufficient device storage.");
    }

    private final byte[] memory;
    private final RandomAccessFile reader;
    private final long length;
    private final long base;
    private File source;
    private Lease lease;

    private MessageBody(byte[] memory) {
        this(memory, "");
    }

    private MessageBody(byte[] memory, String omission) {
        this.omission = omission;
        this.memory = memory;
        reader = null;
        length = memory.length;
        base = 0;
    }

    private MessageBody(File file, boolean temporary) throws IOException {
        this(file, temporary, 0, file.length());
    }

    private MessageBody(File file, boolean temporary, long offset, long size) throws IOException {
        omission = "";
        memory = null;
        reader = new RandomAccessFile(file, "r");
        if (offset < 0 || size < 0 || size > reader.length() - offset) {
            reader.close();
            throw new IOException("Invalid captured body extent");
        }
        base = offset;
        length = size;
        source = file;
        lease = new Lease(this, reader, temporary ? file : null);
        leases.add(lease);
    }

    private MessageBody(MessageBody source, long size, String note) {
        if (size < 0 || size > source.length || note == null || note.isBlank())
            throw new IllegalArgumentException("Invalid body prefix");
        retained = source;
        memory = source.memory;
        reader = source.reader;
        length = size;
        base = source.base;
        omission = note;
        this.source = source.source;
    }

    MessageBody prefix(long size, String note) {
        return new MessageBody(this, size, note);
    }

    static MessageBody fileRange(File file, long offset, long length, String note)
            throws IOException {
        return new MessageBody(file, false, offset, length).prefix(length, note);
    }

    public static MessageBody of(byte[] bytes) {
        return new MessageBody(Objects.requireNonNull(bytes));
    }

    static MessageBody file(File file) throws IOException {
        return file.length() <= MEMORY_LIMIT
                ? of(java.nio.file.Files.readAllBytes(file.toPath()))
                : new MessageBody(file, false);
    }

    static MessageBody fileRange(File file, long offset, long length) throws IOException {
        return new MessageBody(file, false, offset, length);
    }

    synchronized String storedName(File root, String exchange) {
        return omission.isEmpty()
                        && lease != null
                        && source != null
                        && base == 0
                        && lease.temporary == null
                        && root.equals(source.getParentFile())
                        && source.getName().startsWith(exchange + "-")
                        && (source.getName().endsWith("-response")
                                || source.getName().endsWith("-request"))
                        && source.isFile()
                        && source.length() == length
                ? source.getName()
                : null;
    }

    synchronized boolean promote(File target) throws IOException {
        if (!omission.isEmpty() || lease == null || lease.temporary == null || base != 0)
            return false;
        try {
            java.nio.file.Files.move(
                    source.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unavailable) {
            return false;
        }
        source = target;
        lease.temporary = null;
        return true;
    }

    private final Map<String, File> sidecars = new HashMap<>();

    synchronized String sidecar(File root, String prefix) throws IOException {
        String key = root.getAbsolutePath() + "/" + prefix;
        File saved = sidecars.get(key);
        if (saved != null && saved.isFile() && saved.length() == length) return saved.getName();
        if (omission.isEmpty()
                && source != null
                && base == 0
                && source.length() == length
                && root.equals(source.getParentFile())
                && source.getName().startsWith(prefix)
                && source.isFile()) {
            sidecars.put(key, source);
            return source.getName();
        }
        File target = new File(root, prefix + UUID.randomUUID());
        if (omission.isEmpty()
                && source != null
                && base == 0
                && source.length() == length
                && source.isFile())
            try {
                java.nio.file.Files.createLink(target.toPath(), source.toPath());
                sidecars.put(key, target);
                return target.getName();
            } catch (IOException | UnsupportedOperationException unavailable) {
                /* Fall back to a bounded copy. */
            }
        File part = new File(root, target.getName() + ".new");
        try {
            try (FileOutputStream output = new FileOutputStream(part)) {
                copyTo(output);
                output.getFD().sync();
            }
            java.nio.file.Files.move(
                    part.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            sidecars.put(key, target);
            return target.getName();
        } finally {
            part.delete();
        }
    }

    public long length() {
        return length;
    }

    boolean onDisk() {
        return reader != null;
    }

    public InputStream open() {
        if (memory != null) return new ByteArrayInputStream(memory, 0, (int) length);
        return new InputStream() {
            long position;
            boolean closed;

            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 255;
            }

            public int read(byte[] bytes, int offset, int count) throws IOException {
                if (offset < 0 || count < 0 || count > bytes.length - offset)
                    throw new IndexOutOfBoundsException();
                if (closed) throw new IOException("Body stream is closed");
                if (count == 0) return 0;
                if (position >= length) return -1;
                int n;
                synchronized (MessageBody.this.reader) {
                    MessageBody.this.reader.seek(base + position);
                    n =
                            MessageBody.this.reader.read(
                                    bytes, offset, (int) Math.min(count, length - position));
                }
                if (n < 0) throw new EOFException("Captured body file was truncated");
                position += n;
                return n;
            }

            public int available() {
                return (int) Math.min(Integer.MAX_VALUE, Math.max(0, length - position));
            }

            public long skip(long count) {
                long n = Math.min(Math.max(0, count), length - position);
                position += n;
                return n;
            }

            public void close() {
                closed = true;
            }
        };
    }

    byte[] range(long offset, int count) throws IOException {
        if (offset < 0 || offset > length || count < 0)
            throw new IllegalArgumentException("Invalid body range");
        int size = (int) Math.min(count, length - offset);
        byte[] bytes = new byte[size];
        if (memory != null) {
            System.arraycopy(memory, (int) offset, bytes, 0, size);
            return bytes;
        }
        synchronized (reader) {
            reader.seek(base + offset);
            reader.readFully(bytes);
        }
        return bytes;
    }

    byte[] preview(int limit) throws IOException {
        return range(0, (int) Math.min(length, limit));
    }

    /** Compatibility for bounded editors and older callers; never silently truncates network data. */
    byte[] bytes() {
        if (length > HttpCodec.MAX_BODY)
            throw new IllegalStateException(
                    "Use the captured body stream for bodies larger than 8 MiB");
        if (memory != null)
            return length == memory.length ? memory : Arrays.copyOf(memory, (int) length);
        try {
            return range(0, (int) length);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    void copyTo(OutputStream output) throws IOException {
        try (InputStream input = open()) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
        }
    }

    static final class Builder implements AutoCloseable {
        private ByteArrayOutputStream memory = new ByteArrayOutputStream();
        private File file;
        private OutputStream output;
        private FileOutputStream disk;
        private long length;
        private MessageBody finished;

        void append(io.netty.buffer.ByteBuf bytes) throws IOException {
            try {
                appendBytes(bytes);
            } catch (IOException error) {
                StorageGuard.report(error);
                throw error;
            }
        }

        private void appendBytes(io.netty.buffer.ByteBuf bytes) throws IOException {
            if (finished != null) throw new IOException("Capture already finished");
            int size = bytes.readableBytes();
            if (size > 0 && (file != null || length + size > MEMORY_LIMIT))
                StorageGuard.requireWritable();
            if (file == null && length + size > MEMORY_LIMIT) {
                file = File.createTempFile("gingersnap-body-", ".capture", directory);
                try {
                    disk = new FileOutputStream(file);
                    output = new BufferedOutputStream(disk, 64 * 1024);
                    memory.writeTo(output);
                    memory = null;
                } catch (IOException error) {
                    close();
                    file = null;
                    disk = null;
                    throw error;
                }
            }
            if (size > 0) {
                if (file == null) {
                    byte[] part = new byte[size];
                    bytes.getBytes(bytes.readerIndex(), part);
                    memory.write(part);
                } else bytes.getBytes(bytes.readerIndex(), output, size);
                length += size;
            }
        }

        MessageBody finish() throws IOException {
            try {
                return finishBody();
            } catch (IOException error) {
                StorageGuard.report(error);
                throw error;
            }
        }

        private MessageBody finishBody() throws IOException {
            if (finished == null) {
                if (output != null) {
                    try (OutputStream finishing = output) {
                        finishing.flush();
                        disk.getFD().sync();
                    } finally {
                        output = null;
                    }
                }
                finished = file == null ? of(memory.toByteArray()) : new MessageBody(file, true);
                memory = null;
            }
            return finished;
        }

        public void close() {
            if (output != null)
                try {
                    output.close();
                } catch (IOException ignored) {
                }
            output = null;
            if (finished == null && file != null) file.delete();
        }
    }
}
