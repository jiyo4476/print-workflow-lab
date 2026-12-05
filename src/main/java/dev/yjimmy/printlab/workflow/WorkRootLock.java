package dev.yjimmy.printlab.workflow;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An exclusive lock on a work root ({@code work/.printlab.lock}), held while the app runs. Only
 * the holder may treat an unfinished job there as abandoned: a second app on the same folders
 * would otherwise fail the jobs the first one is still running. The operating system releases
 * the lock if the process dies, so a crash never leaves it stuck.
 */
public final class WorkRootLock implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WorkRootLock.class);

    /** The lock file's name in the work root. */
    public static final String FILE_NAME = ".printlab.lock";

    private final FileChannel channel;
    private final FileLock lock;

    private WorkRootLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * Takes the lock, creating the work root if needed.
     *
     * @return the lock, or {@code null} if another app (or this one) already holds it
     */
    public static WorkRootLock tryAcquire(Path workRoot) throws IOException {
        Files.createDirectories(workRoot);
        FileChannel channel = FileChannel.open(workRoot.resolve(FILE_NAME),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock != null) {
                return new WorkRootLock(channel, lock);
            }
        } catch (OverlappingFileLockException heldInThisProcess) {
            // Fall through: held, like a lock another process has.
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
        channel.close();
        return null;
    }

    /**
     * Takes the lock for an app that is starting, logging why when it can't.
     *
     * @return the lock, or {@code null} if it is held elsewhere or the lock file can't be opened;
     *     the caller then leaves unfinished jobs alone
     */
    public static WorkRootLock acquireForStartup(Path workRoot) {
        try {
            WorkRootLock lock = tryAcquire(workRoot);
            if (lock == null) {
                log.warn("Another app is using {}: unfinished jobs there are left alone",
                        workRoot.toAbsolutePath());
            }
            return lock;
        } catch (IOException e) {
            log.warn("Could not lock {} ({}): unfinished jobs there are left alone",
                    workRoot.toAbsolutePath(), e.toString());
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
    }
}
