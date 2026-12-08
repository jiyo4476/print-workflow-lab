package dev.yjimmy.printlab.web;

import dev.yjimmy.printlab.store.JdbcJobStore;
import dev.yjimmy.printlab.store.StoredJob;
import dev.yjimmy.printlab.workflow.ErrorFolder;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.StepOutcome;
import dev.yjimmy.printlab.workflow.StepRecord;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fails the jobs a killed or stopped app left unfinished. Nothing would ever run them again, and
 * a job saved as processing can't be retried.
 *
 * <p>Run at startup, before anything queues a job. Only jobs with a work folder under this app's
 * work root are touched, so another instance sharing the database keeps its own.
 */
final class StartupReconciler {

    private static final Logger log = LoggerFactory.getLogger(StartupReconciler.class);

    private static final int PAGE = 200;
    private static final String MESSAGE = "the app stopped while this job was unfinished; ";

    private final JdbcJobStore jobs;
    private final Path workRoot;
    private final ErrorFolder errorFolder;
    private final Clock clock;

    StartupReconciler(JdbcJobStore jobs, Path workRoot, Path errorDir, Clock clock) {
        this.jobs = jobs;
        this.workRoot = workRoot;
        this.errorFolder = new ErrorFolder(errorDir);
        this.clock = clock;
    }

    void run() {
        List<StoredJob> unfinished = new ArrayList<>();
        try {
            // All read before any is changed, so changing them doesn't shift the pages.
            for (JobState state : List.of(JobState.RECEIVED, JobState.PROCESSING)) {
                List<StoredJob> page;
                int offset = 0;
                do {
                    page = jobs.listByState(state, PAGE, offset);
                    unfinished.addAll(page);
                    offset += page.size();
                } while (page.size() == PAGE);
            }
        } catch (IOException e) {
            log.warn("Could not look for unfinished jobs: {}", e.toString());
            return;
        }
        for (StoredJob stored : unfinished) {
            try {
                fail(stored.summary());
            } catch (IOException | RuntimeException e) {
                log.warn("{} was left unfinished and could not be failed: {}",
                        stored.summary().id(), e.toString());
            }
        }
    }

    private void fail(JobSummary summary) throws IOException {
        Path workDir = workRoot.resolve(summary.id());
        String inputName = summary.properties().get("inputFileName");
        if (!Files.isDirectory(workDir) || inputName == null) {
            log.warn("{} is unfinished but has no work folder here; left as it is", summary.id());
            return;
        }
        Instant now = clock.instant();
        String step = summary.currentStep();
        List<StepRecord> steps = new ArrayList<>(summary.steps());
        if (step != null) {
            steps.add(new StepRecord(step, summary.phase(), now, now, StepOutcome.FAILED));
        }
        String message = MESSAGE + next(summary);
        Job job = Job.restore(summary.id(), workDir.resolve(inputName), workDir,
                summary.properties(), jobs.findDocuments(summary.id()), steps, JobState.ERROR,
                summary.phase(), step, message);
        // The input goes to the error folder before the job is saved as failed: once it is, a
        // retry (perhaps on another app sharing the database) takes the input from wherever it
        // is, and must not find it in the work folder only to have it moved away here.
        boolean moved;
        try {
            errorFolder.receive(job, step == null ? "(not started)" : step, message, now);
            moved = true;
        } catch (IOException e) {
            moved = false;
            log.warn("{} was left unfinished; could not write its error folder: {}",
                    summary.id(), e.toString());
        }
        // Failed even if the error folder couldn't be written, so it isn't left processing.
        jobs.save(job);
        log.warn("{} was left unfinished; failed it{}", summary.id(),
                moved ? "" : " with its input still in the work folder");
    }

    /** What can be done about the job: a retry needs the step and device it failed on. */
    private static String next(JobSummary summary) {
        if (summary.currentStep() != null
                && summary.properties().containsKey(RetryService.DEVICE_PROPERTY)) {
            return "retry it or resubmit the input";
        }
        return summary.properties().containsKey(ReprintService.PARENT_PROPERTY)
                ? "reprint the documents again" : "resubmit the input";
    }
}
