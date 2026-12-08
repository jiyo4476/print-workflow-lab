package dev.yjimmy.printlab.input;

import dev.yjimmy.printlab.steps.SetJobPropsFromTextFileStep;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.PathMatcher;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Watches a folder and hands each new file matching {@code glob} to a handler: an input device.
 *
 * <p>The handler must <b>claim</b> the file before it returns, by moving it out of the folder. A
 * file still in the folder is therefore one nobody has claimed, and handing it off again is safe.
 * That makes two safety nets possible:
 * <ul>
 *   <li>When the watch service drops events ({@code OVERFLOW}, e.g. a burst of files), the
 *       folder is rescanned at once.</li>
 *   <li>The folder is also rescanned whenever {@code rescanInterval} passes with no new file, so
 *       a file whose handler failed (still locked by the program copying it, say) is retried
 *       rather than left until the next restart. While files keep arriving, it waits.</li>
 * </ul>
 * Files can show up before they're fully written (a large copy over the network, say), so a file
 * is only handed off once its size has stopped changing. Files already present at startup are
 * picked up too. The glob ignores case ({@code *.pdf} matches {@code RUN.PDF}) on every platform.
 *
 * <p>Job tickets ({@code *.jobprops}) are never handed off, whatever the glob: they wait for their
 * input, and {@link JobIntake} moves them with it. A file whose ticket is still being written waits
 * for the ticket too. Any other file that doesn't match the glob is left alone and logged once
 * (not on every rescan), so an operator who drops a file in the wrong folder can find out why
 * nothing happened.
 *
 * <p>Only plain files are handed off. A symbolic link (or a Windows junction, a device, a pipe) is
 * never followed: it is left in the folder and logged once while it stays, and so is an input
 * whose ticket is one (see {@link JobIntake}).
 */
public final class HotFolderWatcher {

    private static final Logger log = LoggerFactory.getLogger(HotFolderWatcher.class);

    /** What happens to a file once it's complete; it must move the file out of the folder. */
    @FunctionalInterface
    public interface FileHandler {
        /** @throws IOException if the file couldn't be claimed; it will be retried */
        void accept(Path file) throws IOException;
    }

    static final Duration STABLE_CHECK = Duration.ofMillis(500);
    static final Duration RESCAN_INTERVAL = Duration.ofSeconds(5);

    private final Path folder;
    private final PathMatcher matcher;
    private final String glob;
    private final FileHandler onFile;
    private final Duration stableCheck;
    private final Duration rescanInterval;
    /** Files whose handler has failed and that are still waiting to be claimed. */
    private final Set<Path> failing = new HashSet<>();
    /** Files that don't match the glob and have been logged, while they're still there. */
    private final Set<Path> unmatched = new HashSet<>();
    private int unmatchedReports;
    /** Links (or inputs whose ticket is one) that have been logged, while they're still there. */
    private final Set<Path> refused = new HashSet<>();
    private int refusedReports;

    /** How a file's size is read; tests pretend a file keeps growing. */
    @FunctionalInterface
    interface Sizer {
        long size(Path file) throws IOException;
    }

    private Sizer sizer = Files::size;
    /** Size checks before giving up on a file for this round: about a minute. */
    private int maxStableChecks = 120;

    /** For tests. */
    void sizeOf(Sizer sizer, int maxStableChecks) {
        this.sizer = sizer;
        this.maxStableChecks = maxStableChecks;
    }

    public HotFolderWatcher(Path folder, String glob, FileHandler onFile) {
        this(folder, glob, onFile, STABLE_CHECK, RESCAN_INTERVAL);
    }

    HotFolderWatcher(Path folder, String glob, FileHandler onFile, Duration stableCheck,
            Duration rescanInterval) {
        this.folder = folder;
        this.glob = glob;
        // Match on lowercase names: Windows ignores case in globs and Linux doesn't.
        this.matcher = folder.getFileSystem().getPathMatcher(
                "glob:" + glob.toLowerCase(Locale.ROOT));
        this.onFile = onFile;
        this.stableCheck = stableCheck;
        this.rescanInterval = rescanInterval;
    }

    /** Blocks, watching the folder until the thread is interrupted. */
    public void watch() throws IOException, InterruptedException {
        Files.createDirectories(folder);
        try (WatchService watcher = folder.getFileSystem().newWatchService()) {
            // Register before the first scan, so a file arriving between the two isn't missed.
            folder.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
            log.info("Watching {} for {}", folder.toAbsolutePath(), glob);
            scan();
            while (true) {
                WatchKey key = watcher.poll(rescanInterval.toMillis(), TimeUnit.MILLISECONDS);
                if (key == null) {
                    scan();
                    continue;
                }
                handle(key.pollEvents());
                if (!key.reset()) {
                    throw new IOException("Hot folder no longer accessible: " + folder);
                }
            }
        }
    }

    /** Hands off the files these events name, or rescans the folder if events were lost. */
    void handle(List<WatchEvent<?>> events) throws IOException, InterruptedException {
        List<Path> created = new ArrayList<>();
        boolean overflow = false;
        for (WatchEvent<?> event : events) {
            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                overflow = true;
            } else if (event.context() instanceof Path name) {
                created.add(folder.resolve(name));
            }
        }
        if (overflow) {
            log.warn("Events for {} were lost (overflow); rescanning it", folder);
            scan();
            return;
        }
        for (Path file : created) {
            Kind kind = kindOf(file);
            if (kind == Kind.GONE || kind == Kind.DIRECTORY || isJobTicket(file)) {
                continue;
            }
            if (kind == Kind.LINK) {
                noteRefused(file, "it is a symbolic link or other special file");
            } else if (matches(file)) {
                handOff(file);
            } else {
                noteUnmatched(file);
            }
        }
    }

    /** Hands off every matching file in the folder, in name order: unclaimed by definition. */
    void scan() throws IOException, InterruptedException {
        List<Path> files = new ArrayList<>();
        List<Path> others = new ArrayList<>();
        List<Path> links = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path file : stream) {
                Kind kind = kindOf(file);
                if (kind == Kind.GONE || kind == Kind.DIRECTORY || isJobTicket(file)) {
                    continue;
                }
                if (kind == Kind.LINK) {
                    links.add(file);
                } else {
                    (matches(file) ? files : others).add(file);
                }
            }
        }
        files.sort(null);
        failing.retainAll(files);
        // Forget files that have gone, so one dropped again with the same name is logged again.
        unmatched.retainAll(others);
        others.sort(null);
        others.forEach(this::noteUnmatched);
        Set<Path> present = new HashSet<>(files);
        present.addAll(links);
        refused.retainAll(present);
        links.sort(null);
        links.forEach(link -> noteRefused(link, "it is a symbolic link or other special file"));
        for (Path file : files) {
            handOff(file);
        }
    }

    /** What a folder entry is, judged without following links. */
    private enum Kind { PLAIN, LINK, DIRECTORY, GONE }

    private static Kind kindOf(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (attributes.isRegularFile()) {
                return Kind.PLAIN;
            }
            return attributes.isDirectory() ? Kind.DIRECTORY : Kind.LINK;
        } catch (IOException e) {
            return Kind.GONE;
        }
    }

    private boolean matches(Path file) {
        return !isJobTicket(file)
                && matcher.matches(Path.of(file.getFileName().toString().toLowerCase(Locale.ROOT)));
    }

    /** A job ticket waits for its input and is never a job of its own. */
    static boolean isJobTicket(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT)
                .endsWith(SetJobPropsFromTextFileStep.EXTENSION);
    }

    private void noteUnmatched(Path file) {
        if (unmatched.add(file)) {
            unmatchedReports++;
            log.info("Leaving {} alone: it doesn't match {} for this folder", file, glob);
        }
    }

    private void noteRefused(Path file, String why) {
        if (refused.add(file)) {
            refusedReports++;
            log.warn("Refusing {}: {}; only plain files are picked up, and no link is followed."
                    + " It stays in the folder until it is replaced by a plain file", file, why);
        }
    }

    private void handOff(Path file) throws InterruptedException {
        try {
            // A ticket that is a link is refused with its input, which waits with it, rather
            // than the input going without it (and the link waiting for the next input).
            Path ticket = JobIntake.findTicket(SetJobPropsFromTextFileStep.ticketFor(file));
            if (ticket != null && !JobIntake.isPlainFile(ticket)) {
                noteRefused(file, "its ticket " + ticket.getFileName()
                        + " is a symbolic link or other special file");
                return;
            }
            refused.remove(file);
            waitUntilStable(file);
            // Its ticket, if any, must be complete too: the claim takes it as it is.
            if (ticket != null) {
                try {
                    waitUntilStable(ticket);
                } catch (NoSuchFileException e) {
                    // The ticket went away; the input is still there and goes without it.
                }
            }
            onFile.accept(file);
            if (failing.remove(file)) {
                log.info("Picked up {} after an earlier failure", file);
            }
        } catch (NoSuchFileException e) {
            // Gone already: claimed by an earlier hand-off, or deleted. Nothing to do.
            failing.remove(file);
        } catch (IOException | RuntimeException e) {
            // Warn once per file; the periodic rescan keeps retrying it quietly.
            if (failing.add(file)) {
                log.warn("Could not pick up {}; will retry every {}s: {}", file,
                        rescanInterval.toSeconds(), e.toString());
            } else {
                log.debug("Still could not pick up {}: {}", file, e.toString());
            }
        }
    }

    private void waitUntilStable(Path file) throws IOException, InterruptedException {
        long previous = -1;
        long size = sizer.size(file);
        for (int checks = 0; size != previous; checks++) {
            if (checks == maxStableChecks) {
                // Let the other files through; the rescan comes back to this one.
                throw new IOException(file.getFileName() + " is still being written");
            }
            Thread.sleep(stableCheck.toMillis());
            previous = size;
            size = sizer.size(file);
        }
    }

    /** How many times a non-matching file has been logged. */
    int unmatchedReports() {
        return unmatchedReports;
    }

    /** How many times a link (or an input whose ticket is one) has been logged and refused. */
    int refusedReports() {
        return refusedReports;
    }

    /** Files whose hand-off has failed and that are waiting for a retry. */
    Set<Path> failing() {
        return Set.copyOf(failing);
    }
}
