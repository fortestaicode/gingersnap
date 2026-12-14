package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.IOException;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public class StorageGuardTest {
    @Test
    public void lowWatermarkAndRecoveryHaveHysteresis() {
        AtomicLong free = new AtomicLong(StorageGuard.PAUSE_BYTES);
        AtomicInteger changes = new AtomicInteger();
        var guard = new StorageGuard(free::get, changes::incrementAndGet);
        assertFalse(guard.refresh(true));
        free.decrementAndGet();
        assertTrue(guard.refresh(true));
        assertEquals(1, changes.get());
        free.set(StorageGuard.RESUME_BYTES - 1);
        assertTrue(guard.refresh(true));
        assertEquals(1, changes.get());
        free.incrementAndGet();
        assertFalse(guard.refresh(true));
        assertEquals(2, changes.get());
    }

    @Test
    public void fullDiskAndQuotaAreRecognizedThroughWrappedAndSuppressedErrors() {
        assertTrue(
                StorageGuard.spaceFailure(
                        new IOException(
                                "Saving",
                                new IOException(
                                        "write failed: ENOSPC (No space left on device)"))));
        assertTrue(
                StorageGuard.spaceFailure(
                        new IOException("database or disk is full (code 13 SQLITE_FULL)")));
        var error = new IOException("Copy failed");
        error.addSuppressed(new IOException("EDQUOT"));
        assertTrue(StorageGuard.spaceFailure(error));
        assertFalse(StorageGuard.spaceFailure(new IOException("Broken pipe")));
        assertFalse(StorageGuard.spaceFailure(new IOException("Permission denied")));
    }

    @Test
    public void actualWriteFailureBlocksEvenIfAnEarlierProbeReportedSpace() {
        StorageGuard previous = StorageGuard.current;
        try {
            var guard = new StorageGuard(() -> StorageGuard.RESUME_BYTES * 2, () -> {});
            StorageGuard.current = guard;
            assertFalse(StorageGuard.paused());
            assertTrue(StorageGuard.report(new IOException("ENOSPC")));
            assertTrue(StorageGuard.paused());
            try {
                StorageGuard.requireWritable();
                fail();
            } catch (StorageGuard.Unavailable expected) {
            }
            assertFalse(guard.refresh(true));
        } finally {
            StorageGuard.current = previous;
        }
    }
}
