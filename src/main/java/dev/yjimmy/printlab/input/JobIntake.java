package dev.yjimmy.printlab.input;

import dev.yjimmy.printlab.steps.SetJobPropsFromTextFileStep;
import dev.yjimmy.printlab.workflow.ErrorFolder;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobSummaryWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Claims a file from a hot folder as a new job: moves it into {@code <workRoot>/<jobId>/}, so it
 * can never be picked up twice, and returns the job. This is the {@link HotFolderWatcher}'s
 * handler contract: if the move fails the file stays where it was, and the watcher retries it.
 *
 * <p>A job ticket next to the input, {@code <input>.jobprops} (say {@code run.pdf.jobprops}),
 * moves with it, for the {@code SetJobPropsFromTextFile} step. Only a ticket already in the
 * folder when the input is claimed goes with it, so copy the ticket in first. The ticket moves
 * first: if it can't be moved (still locked by the program copying it, say), the claim fails and
 * both stay in the hot folder for the watcher to retry, so a ticket is never left behind for a
 * later input of the same name. If the ticket moves but the input can't, the ticket is moved back.
 * Only if that fails too is it left in the work folder (logged as "could not undo a failed
 * claim"), and a later rescan claims the input without it.
 *
 * <p>Only plain files are claimed. An input or ticket that is a symbolic link (or a Windows
 * junction or other reparse point, a device, a pipe) is refused, and both stay where they are: a
 * link in a hot folder could otherwise make the app read, and publish through the API, any file
 * the process can read (a ticket linked to {@code /proc/1/environ}, say). The check is made again
 * on what arrived in the work folder, which only the app writes to, so swapping a file for a link
 * between the check and the move doesn't get one through.
 */
public final class JobIntake {

    private static final Logger log = LoggerFactory.getLogger(JobIntake.class);

    private final Path workRoot;
    private final Supplier<String> ids;
    /** The name each renamed input had in its folder, by job id, so unclaim can restore it. */
    private final Map<String, String> originalNames = new ConcurrentHashMap<>();

    public JobIntake(Path workRoot) {
        this(workRoot, Job::newId);
    }

    /** For tests: {@code ids} gives each new job's id. */
    JobIntake(Path workRoot, Supplier<String> ids) {
        this.workRoot = workRoot;
        this.ids = ids;
    }

    /** The job property naming the input device a job came from. */
    public static final String INPUT_DEVICE = "inputDevice";

    /**
     * Claims {@code file} for the input device {@code device}, recorded as the job's
     * {@link #INPUT_DEVICE} property.
     *
     * @throws IOException as {@link #claim(Path)}
     */
    public Job claim(Path file, String device) throws IOException {
        Job job = claim(file);
        job.properties().put(INPUT_DEVICE, device);
        return job;
    }

    /**
     * @throws IOException if the file or its ticket can't be moved (still locked, gone, ...);
     *     both are put back where they were and the work folder is removed, unless putting one
     *     back fails too: then it stays in the work folder, and a warning is logged
     */
    public Job claim(Path file) throws IOException {
        String id = ids.get();
        Path workDir = workRoot.resolve(id);
        Files.createDirectories(workDir);
        Path expected = SetJobPropsFromTextFileStep.ticketFor(file);
        // The app writes these two next to the input, and would overwrite it.
        String name = file.getFileName().toString();
        if (name.equalsIgnoreCase(JobSummaryWriter.FILE_NAME)
                || name.equalsIgnoreCase(ErrorFolder.ERROR_FILE_NAME)) {
            originalNames.put(id, name);
            name = "input-" + name;
        }
        Path ticket = null;
        Path claimedTicket = null;
        Path input = null;
        try {
            requirePlainFile(file);
            ticket = findTicket(expected);
            if (ticket != null) {
                requirePlainFile(ticket);
            }
            claimedTicket = claimJobTicket(ticket, workDir,
                    SetJobPropsFromTextFileStep.ticketFor(file.resolveSibling(name))
                            .getFileName().toString());
            input = Files.move(file, workDir.resolve(name));
            // Again, now that nobody else can change them: either may have been swapped for a
            // link after the first check.
            requirePlainFile(input);
            if (claimedTicket != null) {
                requirePlainFile(claimedTicket);
            }
        } catch (IOException | RuntimeException e) {
            try {
                if (input != null) {
                    Files.move(input, file);
                }
                if (claimedTicket != null) {
                    Files.move(claimedTicket, ticket);
                }
                Files.deleteIfExists(workDir);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
                log.warn("{}: could not undo a failed claim of {}: {}", id, file, cleanup.toString());
            }
            throw e;
        }
        return new Job(id, input, workDir);
    }

    /**
     * Undoes {@link #claim(Path)} for a job that hasn't run: moves its input, and its ticket if
     * it has one, back into {@code folder}, then removes the empty work folder. A watcher on that
     * folder picks the input up again.
     *
     * @throws IOException if the input can't be moved back; it stays in the job's work folder,
     *     and any ticket already moved is returned to the work folder, unless a different file
     *     has taken its name in {@code folder} since (a new ticket for a new input): that one is
     *     left alone, and a warning is logged
     */
    public void unclaim(Job job, Path folder) throws IOException {
        Path input = job.inputFile();
        Path ticket = SetJobPropsFromTextFileStep.ticketFor(input);
        // Checked before the ticket moves: a newer file of the same name must not get it.
        Path target = folder.resolve(
                originalNames.getOrDefault(job.id(), input.getFileName().toString()));
        if (Files.exists(target)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        // The ticket first: the watcher may pick the input up the moment it's back.
        Path targetTicket = SetJobPropsFromTextFileStep.ticketFor(target);
        boolean movedTicket = Files.isRegularFile(ticket, LinkOption.NOFOLLOW_LINKS);
        // What was sent, so only that comes back if the input can't follow it.
        String sent = movedTicket ? digest(ticket) : null;
        if (movedTicket) {
            Files.move(ticket, targetTicket);
        }
        try {
            Files.move(input, target);
        } catch (IOException | RuntimeException e) {
            if (movedTicket) {
                try {
                    returnTicket(targetTicket, ticket, sent);
                } catch (IOException | RuntimeException cleanup) {
                    e.addSuppressed(cleanup);
                    log.warn("{}: could not put ticket {} back in {}: {}", job.id(),
                            targetTicket, job.workDir(), cleanup.toString());
                }
            }
            throw e;
        }
        originalNames.remove(job.id());
        try {
            Files.deleteIfExists(job.workDir());
        } catch (IOException e) {
            log.debug("{}: work folder {} not removed: {}", job.id(), job.workDir(), e.toString());
        }
    }

    /**
     * Moves a ticket that {@link #unclaim} sent to a hot folder back to the work folder, but only
     * if it is still the file that was sent: anyone can write to a hot folder, and a ticket of
     * the same name may since belong to a new input.
     *
     * @throws IOException if {@code from} is no longer a plain file with the content that was
     *     sent (it is left where it is), or can't be moved
     */
    static void returnTicket(Path from, Path to, String sent) throws IOException {
        requirePlainFile(from);
        if (!digest(from).equals(sent)) {
            throw new FileSystemException(from.toString(), null,
                    "not the ticket that was returned to the hot folder; left there");
        }
        Files.move(from, to);
    }

    /** The SHA-256 of a file's content, in hex. */
    static String digest(Path file) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                sha.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    /**
     * True for a plain file, judged without following links: false for a symbolic link (whatever
     * it points at), a Windows junction or other reparse point, a directory, a device or a pipe,
     * and for nothing at all.
     */
    public static boolean isPlainFile(Path path) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS).isRegularFile();
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * @throws NoSuchFileException if nothing is there
     * @throws FileSystemException if something is there but isn't a plain file
     */
    private static void requirePlainFile(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new FileSystemException(path.toString(), null, "refused: "
                    + (attributes.isSymbolicLink() ? "a symbolic link" : "not a plain file")
                    + "; only plain files are claimed from a hot folder (no link is followed)");
        }
    }

    /**
     * The ticket {@code expected} names, ignoring case in its name as the watcher does (so
     * {@code run.pdf.JOBPROPS} counts on Linux too), or null if there is none. Anything but a
     * directory counts, links included, so that a linked ticket is refused with its input rather
     * than skipped (and left behind for a later input of the same name).
     */
    static Path findTicket(Path expected) throws IOException {
        if (isTicketCandidate(expected)) {
            return expected;
        }
        String name = expected.getFileName().toString();
        try (DirectoryStream<Path> siblings = Files.newDirectoryStream(expected.getParent(),
                path -> path.getFileName().toString().equalsIgnoreCase(name))) {
            for (Path sibling : siblings) {
                if (isTicketCandidate(sibling)) {
                    return sibling;
                }
            }
        }
        return null;
    }

    private static boolean isTicketCandidate(Path path) {
        try {
            return !Files.readAttributes(path, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS).isDirectory();
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Moves the input's ticket into the work folder, if there is one, under the name
     * SetJobPropsFromTextFile looks for, whatever case it arrived in.
     *
     * @return where it went, or null when there's no ticket
     * @throws IOException if it's there but can't be moved
     */
    private static Path claimJobTicket(Path ticket, Path workDir, String name) throws IOException {
        if (ticket == null) {
            return null;
        }
        try {
            return Files.move(ticket, workDir.resolve(name));
        } catch (NoSuchFileException e) {
            // Deleted since the check: the input goes without it. (Not rethrown: the watcher
            // reads NoSuchFileException as "the input is gone".)
            return null;
        }
    }
}
