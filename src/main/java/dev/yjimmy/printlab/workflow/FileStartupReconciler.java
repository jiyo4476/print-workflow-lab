package dev.yjimmy.printlab.workflow;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Without a database, fails the jobs a killed or stopped app left unfinished in
 * {@code work/<jobId>/job.json}: nothing would ever run them again. Their input and ticket go to
 * the error folder, as for any failed job. A work folder with no {@code job.json} (killed before
 * the first save) is only reported. Run at startup, before anything queues a job, and only while
 * holding the {@link WorkRootLock}.
 */
public final class FileStartupReconciler {

    private static final Logger log = LoggerFactory.getLogger(FileStartupReconciler.class);

    static final String MESSAGE =
            "the app stopped while this job was unfinished; resubmit the input";

    private final Path workRoot;
    private final ErrorFolder errorFolder;
    private final Clock clock;
    private final JobSummaryWriter writer = new JobSummaryWriter();

    public FileStartupReconciler(Path workRoot, Path errorDir, Clock clock) {
        this.workRoot = workRoot;
        this.errorFolder = new ErrorFolder(errorDir);
        this.clock = clock;
    }

    public void run() {
        if (!Files.isDirectory(workRoot)) {
            return;
        }
        List<Path> dirs = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(workRoot, Files::isDirectory)) {
            stream.forEach(dirs::add);
        } catch (IOException e) {
            log.warn("Could not look for unfinished jobs in {}: {}", workRoot, e.toString());
            return;
        }
        dirs.sort(null);
        for (Path dir : dirs) {
            try {
                check(dir);
            } catch (IOException | RuntimeException e) {
                log.warn("{} may be unfinished and could not be checked or failed: {}", dir,
                        e.toString());
            }
        }
    }

    private void check(Path dir) throws IOException {
        Path file = dir.resolve(JobSummaryWriter.FILE_NAME);
        if (!Files.isRegularFile(file)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                if (files.iterator().hasNext()) {
                    log.warn("{} has files but no {}: the app stopped before saving the job;"
                            + " resubmit its input", dir, JobSummaryWriter.FILE_NAME);
                }
            }
            return;
        }
        JobSummary summary = JobSummaryWriter.read(file);
        if (summary.state() != JobState.RECEIVED && summary.state() != JobState.PROCESSING) {
            return;
        }
        String inputName = summary.properties().get("inputFileName");
        if (inputName == null) {
            log.warn("{} is unfinished but doesn't name its input; left as it is", dir);
            return;
        }
        Instant now = clock.instant();
        String step = summary.currentStep();
        List<StepRecord> steps = new ArrayList<>(summary.steps());
        if (step != null) {
            steps.add(new StepRecord(step, summary.phase(), now, now, StepOutcome.FAILED));
        }
        Job job = Job.restore(summary.id(), dir.resolve(inputName), dir, summary.properties(),
                List.of(), steps, JobState.ERROR, summary.phase(), step, MESSAGE);
        errorFolder.receive(job, step == null ? "(not started)" : step, MESSAGE, now);
        writer.write(job);
        log.warn("{} was left unfinished; failed it", summary.id());
    }
}
