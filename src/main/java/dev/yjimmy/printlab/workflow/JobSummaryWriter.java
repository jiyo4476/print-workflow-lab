package dev.yjimmy.printlab.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.locks.LockSupport;

/**
 * Writes a job's {@link JobSummary} to {@code <workDir>/job.json}, and reads it back.
 *
 * <p>The file is written to a temp file in the same folder and then moved over the old one, so
 * anyone reading {@code job.json} sees either the previous summary or the new one, never half of
 * one.
 */
public final class JobSummaryWriter {

    public static final String FILE_NAME = "job.json";

    private static final ObjectMapper JSON = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT);

    /** Moves the temp file over the summary. */
    @FunctionalInterface
    interface Mover {
        void move(Path from, Path to) throws IOException;
    }

    private static final int ATTEMPTS = 10;

    private final Mover mover;

    public JobSummaryWriter() {
        this((from, to) -> {
            try {
                Files.move(from, to,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
            }
        });
    }

    JobSummaryWriter(Mover mover) {
        this.mover = mover;
    }

    /** Writes the job's current summary and returns the path of {@code job.json}. */
    public Path write(Job job) throws IOException {
        Path target = job.workDir().resolve(FILE_NAME);
        Path temp = Files.createTempFile(job.workDir(), "job-", ".json.tmp");
        try {
            JSON.writeValue(temp.toFile(), JobSummary.of(job));
            replace(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
        return target;
    }

    /**
     * Windows refuses to replace a file someone has open, so a reader is given a moment to
     * finish.
     */
    private void replace(Path temp, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                mover.move(temp, target);
                return;
            } catch (AccessDeniedException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                LockSupport.parkNanos(attempt * 5_000_000L);
            }
        }
    }

    public static JobSummary read(Path file) throws IOException {
        return JSON.readValue(file.toFile(), JobSummary.class);
    }
}
