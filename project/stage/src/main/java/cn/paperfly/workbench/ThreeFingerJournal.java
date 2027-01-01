package cn.paperfly.workbench;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.HashSet;

/** One recovery bit, held exclusively from before the write until verified restoration. */
final class ThreeFingerJournal implements ThreeFingerLease.Journal {
    private final Path path;
    private FileChannel channel;
    private FileLock lock;

    ThreeFingerJournal(Path path) { this.path = path; }

    private void acquire() throws IOException {
        if (channel != null) throw new IOException("Gesture journal already locked");
        FileChannel file = FileChannel.open(path, new HashSet<>(Arrays.asList(StandardOpenOption.CREATE,
                StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            lock = file.tryLock();
            if (lock == null) throw new IOException("Another helper owns the gesture switch");
            channel = file;
        } finally {
            if (channel != file) file.close();
        }
    }

    @Override public boolean pending() throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false;
        acquire();
        try {
            ByteBuffer value = ByteBuffer.allocate(1);
            if (channel.size() == 1 && channel.read(value, 0) == 1 && value.get(0) == 1) return true;
        } catch (IOException | RuntimeException error) {
            detach().close();
            throw error;
        }
        detach().close();
        return false;
    }

    @Override public void mark(boolean pending) throws IOException {
        if (pending) {
            acquire();
            boolean fresh = false;
            try {
                if (channel.size() != 0) throw new IOException("Pending gesture restoration");
                fresh = true;
                if (channel.write(ByteBuffer.wrap(new byte[]{1}), 0) != 1) {
                    throw new IOException("Cannot mark gesture restoration");
                }
                channel.force(true);
            } catch (IOException | RuntimeException error) {
                // A failed flush can still leave our byte visible. Never erase a pre-existing one.
                if (fresh) clearAndClose(detach());
                else detach().close();
                throw error;
            }
        } else if (channel != null || pending()) {
            // A retry after a failed cleanup must reacquire the lock and validate the marker.
            clearAndClose(detach());
        }
    }

    static void clearAndClose(FileChannel file) throws IOException {
        try (FileChannel held = file) {
            held.truncate(0);
            held.force(true);
        }
    }

    private FileChannel detach() {
        FileChannel held = channel;
        channel = null;
        lock = null;
        return held;
    }
}
