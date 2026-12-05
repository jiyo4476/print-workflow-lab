package dev.yjimmy.printlab.workflow;

import dev.yjimmy.printlab.workflow.rules.Condition;
import dev.yjimmy.printlab.workflow.rules.RuleParser;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a job through every step of a workflow in order, stopping on the first failure.
 *
 * <p>Steps are grouped into {@link Phase}s (receive, prepare, assemble, print, insert, complete)
 * and run phase by phase. The job's {@link Job#phase()} is the phase of the step it's on; it
 * starts in receive and ends in complete, whether or not those phases have steps. A failed job
 * stays in the phase of the step that failed.
 *
 * <p>A step with a {@code when:} condition runs only if the condition holds for the job's
 * properties at that point; otherwise it's recorded as {@code SKIPPED}.
 *
 * <p>Every step is timed and recorded on the job, and the job is saved through its
 * {@link JobStore} after each one (by default, {@code work/<jobId>/job.json}). When a step throws,
 * the job goes to ERROR, later steps don't run, and the input file moves to the
 * {@link ErrorFolder} with an {@code error.txt}.
 *
 * <p>An interrupted thread (a shutdown, say) fails the job the same way, saying it was
 * interrupted, and {@link #run} returns with the thread's interrupt flag still set.
 */
public final class WorkflowEngine {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEngine.class);

    private final WorkflowDefinition definition;
    private final List<NamedStep> steps = new ArrayList<>();
    private final ErrorFolder errorFolder;
    private final Clock clock;
    private final JobStore store;

    /** @param when the step's condition, or {@code null} to always run */
    private record NamedStep(String name, Phase phase, Step step, Condition when) {}

    /**
     * Saves each job's state as {@code work/<jobId>/job.json}.
     *
     * @param errorDir root of the error folder; each failed job gets {@code <errorDir>/<jobId>/}
     * @param clock source of every step's start and finish time
     */
    public WorkflowEngine(
            WorkflowDefinition definition, StepRegistry registry, Path errorDir, Clock clock) {
        this(definition, registry, errorDir, clock, new FileJobStore());
    }

    /**
     * @param store where each job is saved after every step (see {@link JobStore})
     */
    public WorkflowEngine(WorkflowDefinition definition, StepRegistry registry, Path errorDir,
            Clock clock, JobStore store) {
        this.definition = definition;
        this.errorFolder = new ErrorFolder(errorDir);
        this.clock = clock;
        this.store = store;
        // Build every step up front so a bad workflow file fails at startup, not mid-job.
        for (WorkflowDefinition.StepDefinition def : definition.steps()) {
            steps.add(new NamedStep(def.name(), def.phase(), registry.create(def), when(def)));
        }
    }

    private static Condition when(WorkflowDefinition.StepDefinition def) {
        if (def.when() == null) {
            return null;
        }
        try {
            return RuleParser.parse(def.when());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Step '" + def.name() + "' has an invalid 'when': " + e.getMessage(), e);
        }
    }

    public void run(Job job) {
        log.info("{} starting workflow '{}'", job, definition.name());
        runFrom(job, 0);
    }

    /**
     * Runs a failed job again from {@code step}, the step that failed (PRD-15). The steps before
     * it are not run again: the job keeps the documents and properties its last completed step
     * left. The job's documents and properties are rolled back to that state when a step fails,
     * so this works on what was saved.
     *
     * @throws IllegalArgumentException if the workflow has no step called {@code step}
     * @throws IllegalStateException if that step is not {@linkplain Step#resumable() resumable}
     */
    public void resume(Job job, String step) {
        checkCanResume(step);
        NamedStep s = steps.get(indexOf(step));
        log.info("{} resuming workflow '{}' at step '{}'", job, definition.name(), step);
        Instant now = clock.instant();
        job.addStepRecord(new StepRecord(s.name(), s.phase(), now, now, StepOutcome.RETRIED));
        runFrom(job, indexOf(step));
    }

    /**
     * Says whether {@link #resume} could run from {@code step}, without running anything, so a
     * retry can refuse before it moves any files.
     *
     * @throws IllegalArgumentException if the workflow has no step called {@code step}
     * @throws IllegalStateException if that step is not resumable
     */
    public void checkCanResume(String step) {
        if (!steps.get(indexOf(step)).step().resumable()) {
            throw new IllegalStateException("step '" + step + "' cannot be run again on its own;"
                    + " resubmit the input to run the job from the start");
        }
    }

    /**
     * Fails a job that was queued but never run (the app is stopping), as a step failure would:
     * the input goes to the error folder and the job is saved in ERROR at {@code step}, so it can
     * be retried or resubmitted rather than being left in the work folder.
     *
     * @param step the step it would have started at, or {@code null} for the first
     * @throws IllegalArgumentException if the workflow has no step called {@code step}
     */
    public void abandon(Job job, String step, String reason) {
        if (step == null && steps.isEmpty()) {
            return;
        }
        NamedStep s = steps.get(step == null ? 0 : indexOf(step));
        job.moveTo(JobState.PROCESSING, s.phase(), s.name());
        fail(job, s, clock.instant(), reason, null, Snapshot.of(job));
    }

    private int indexOf(String step) {
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).name().equals(step)) {
                return i;
            }
        }
        throw new IllegalArgumentException("workflow '" + definition.name() + "' has no step '"
                + step + "'");
    }

    /**
     * The saved job always names the step that is still to finish: it is saved on entering the
     * first step, and each later save records one step as done and moves to the next in one go.
     * A job the app stopped in the middle of is failed at the saved step (and retried from it),
     * so that must never be a step that already ran.
     */
    private void runFrom(Job job, int start) {
        moveToStep(job, start);
        // An interrupted thread can't write through NIO channels; the failure below saves it.
        if (start < steps.size() && !Thread.currentThread().isInterrupted()) {
            saveJob(job);
        }
        for (int i = start; i < steps.size(); i++) {
            NamedStep s = steps.get(i);
            Instant startedAt = clock.instant();
            Snapshot before = Snapshot.of(job);
            if (Thread.interrupted()) {
                // Interrupted between steps: don't start another one.
                fail(job, s, startedAt, "interrupted before the step started; resubmit"
                        + " the input to run it again", null, before);
                Thread.currentThread().interrupt();
                return;
            }
            log.info("{} -> step '{}'", job.id(), s.name());
            boolean skipped;
            try {
                // Inside the try: a regex condition on a very long property can overflow.
                skipped = s.when() != null && !s.when().test(job.properties());
                if (!skipped) {
                    s.step().execute(job);
                }
            } catch (Exception | StackOverflowError | LinkageError e) {
                // StackOverflowError: PDFBox can recurse too deep on a deeply nested or malformed
                // PDF. LinkageError: a missing or broken class. Both are about this one job, so
                // the job fails cleanly. Other Errors (OutOfMemoryError, ...) are left to escape,
                // except that the PDF split steps turn running out of heap into an exception
                // themselves (steps/HeapLimit), since the memory they use is theirs alone.
                //
                // An interrupt means someone wants this thread to stop (a shutdown, say). The job
                // can't finish, so it fails like any other and its input goes to the error folder
                // to be resubmitted. The interrupt flag is cleared while the error folder is
                // written (an interrupted thread can't write files through NIO channels) and
                // then restored, so the caller still sees it.
                boolean interrupted = Thread.interrupted() || e instanceof InterruptedException;
                String message = interrupted
                        ? "interrupted before the step finished (" + describe(e)
                                + "); resubmit the input to run it again"
                        : describe(e);
                fail(job, s, startedAt, message, e, before);
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            if (skipped) {
                log.info("{} skipped step '{}': its 'when' is false", job.id(), s.name());
            }
            job.addStepRecord(new StepRecord(s.name(), s.phase(), startedAt, clock.instant(),
                    skipped ? StepOutcome.SKIPPED : StepOutcome.COMPLETED));
            moveToStep(job, i + 1);
            saveJob(job);
        }
        if (start >= steps.size()) {
            saveJob(job);
        }
        log.info("{} complete: {} documents", job, job.documents().size());
    }

    /** Moves the job to the step at {@code index}, or completes it if there is no such step. */
    private void moveToStep(Job job, int index) {
        if (index >= steps.size()) {
            // A finished job is in the complete phase, whether or not that phase has steps.
            job.moveTo(JobState.COMPLETE, Phase.COMPLETE, null);
            return;
        }
        NamedStep next = steps.get(index);
        if (next.phase() != job.phase()) {
            log.info("{} entered phase '{}'", job.id(), next.phase().yamlName());
        }
        job.moveTo(JobState.PROCESSING, next.phase(), next.name());
    }

    /**
     * Records the failure. The job goes back to its state before the failed step, so the record
     * (and a retry, PRD-15) has the documents and properties the last completed step left; the
     * failed step's partial changes are dropped.
     */
    private void fail(Job job, NamedStep s, Instant startedAt, String message, Throwable e,
            Snapshot before) {
        Instant failedAt = clock.instant();
        before.restoreTo(job);
        job.fail(s.name(), message);
        job.addStepRecord(
                new StepRecord(s.name(), s.phase(), startedAt, failedAt, StepOutcome.FAILED));
        log.error("{} failed in phase '{}', step '{}': {}",
                job.id(), s.phase().yamlName(), s.name(), message, e);
        saveJob(job);
        try {
            Path dir = errorFolder.receive(job, s.name(), message, failedAt);
            log.info("{} moved to {}", job.id(), dir);
        } catch (IOException ioe) {
            log.error("{} could not be moved to the error folder {}: {}",
                    job.id(), errorFolder.root(), ioe.toString());
        }
    }

    /**
     * The job's documents and properties as they were before a step, copied so that changes the
     * step makes to them don't show here. Documents are copied one by one, since a document's
     * properties map is mutable.
     */
    private record Snapshot(List<Document> documents, Map<String, String> properties) {

        static Snapshot of(Job job) {
            List<Document> docs = job.documents().stream().map(d ->
                    new Document(d.sequence(), d.file(), d.properties(), d.inputSequence()))
                    .toList();
            return new Snapshot(docs, new LinkedHashMap<>(job.properties()));
        }

        void restoreTo(Job job) {
            job.documents().clear();
            job.documents().addAll(documents);
            job.properties().clear();
            job.properties().putAll(properties);
        }
    }

    /**
     * The exception's message, or its class name when it has none (a bare NPE, say). A file
     * system exception without a reason has only the path as its message, which says nothing
     * (and the dashboard hides server paths), so what went wrong is put first.
     */
    private static String describe(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            return e.getClass().getName();
        }
        if (e instanceof FileSystemException f && f.getReason() == null) {
            return problem(f) + ": " + message;
        }
        return message;
    }

    private static String problem(FileSystemException e) {
        return switch (e) {
            case NoSuchFileException x -> "no such file or folder";
            case FileAlreadyExistsException x -> "already exists";
            case AccessDeniedException x -> "access denied";
            case DirectoryNotEmptyException x -> "folder not empty";
            case NotDirectoryException x -> "not a folder";
            default -> e.getClass().getSimpleName();
        };
    }

    /**
     * The saved state is a record of the job, not part of its output, so failing to save it is
     * logged rather than failing the job.
     */
    private void saveJob(Job job) {
        try {
            store.save(job);
        } catch (IOException e) {
            log.warn("{} could not be saved: {}", job.id(), e.toString());
        }
    }
}
