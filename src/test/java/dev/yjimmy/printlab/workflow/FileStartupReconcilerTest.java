package dev.yjimmy.printlab.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;

import dev.yjimmy.printlab.testsupport.TickingClock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FileStartupReconcilerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    /** A job.json as a killed app left it, with its input still in the work folder. */
    private Path leftBehind(Path work, String id, JobState state, String currentStep)
            throws Exception {
        Path dir = Files.createDirectories(work.resolve(id));
        Path input = Files.writeString(dir.resolve("run.pdf"), "x");
        Files.writeString(dir.resolve("run.pdf.jobprops"), "customer=ACME\n");
        Job job = Job.restore(id, input, dir, Map.of("inputFileName", "run.pdf"), List.of(),
                List.of(), state, Phase.PREPARE, currentStep, null);
        new JobSummaryWriter().write(job);
        return dir;
    }

    @Test
    public void aJobLeftProcessingIsFailedAndItsInputGoesToTheErrorFolder() throws Exception {
        Path work = folder.newFolder("work").toPath();
        Path error = folder.getRoot().toPath().resolve("error");
        Path dir = leftBehind(work, "j1", JobState.PROCESSING, "split");

        new FileStartupReconciler(work, error, TickingClock.oneSecondTicks()).run();

        JobSummary saved = JobSummaryWriter.read(dir.resolve(JobSummaryWriter.FILE_NAME));
        assertEquals("state", JobState.ERROR, saved.state());
        assertEquals("the failed step is kept", "split", saved.currentStep());
        assertThat(saved.errorMessage()).startsWith("the app stopped while this job was unfinished")
                .contains("resubmit the input");
        assertThat(saved.steps()).last().satisfies(s -> {
            assertEquals("step", "split", s.name());
            assertEquals("outcome", StepOutcome.FAILED, s.outcome());
        });
        assertThat(error.resolve("j1").resolve("run.pdf")).exists();
        assertThat(error.resolve("j1").resolve("run.pdf.jobprops")).exists();
        assertThat(error.resolve("j1").resolve(ErrorFolder.ERROR_FILE_NAME)).exists();
        assertThat(dir.resolve("run.pdf")).doesNotExist();
    }

    @Test
    public void aJobLeftReceivedIsFailedAsNotStarted() throws Exception {
        Path work = folder.newFolder("work").toPath();
        Path error = folder.getRoot().toPath().resolve("error");
        Path dir = leftBehind(work, "j2", JobState.RECEIVED, null);

        new FileStartupReconciler(work, error, TickingClock.oneSecondTicks()).run();

        JobSummary saved = JobSummaryWriter.read(dir.resolve(JobSummaryWriter.FILE_NAME));
        assertEquals("state", JobState.ERROR, saved.state());
        assertThat(saved.steps()).isEmpty();
        assertThat(Files.readString(error.resolve("j2").resolve(ErrorFolder.ERROR_FILE_NAME)))
                .contains("(not started)");
    }

    @Test
    public void finishedJobsAndFoldersWithoutAJobFileAreLeftAlone() throws Exception {
        Path work = folder.newFolder("work").toPath();
        Path error = folder.getRoot().toPath().resolve("error");
        Path complete = leftBehind(work, "done", JobState.COMPLETE, null);
        Path failed = leftBehind(work, "failed", JobState.ERROR, "split");
        Path bare = Files.createDirectories(work.resolve("bare"));
        Files.writeString(bare.resolve("run.pdf"), "x");
        Files.writeString(work.resolve("stray.txt"), "not a job folder");
        String before = Files.readString(complete.resolve(JobSummaryWriter.FILE_NAME));

        new FileStartupReconciler(work, error, TickingClock.oneSecondTicks()).run();

        assertEquals("a complete job is untouched", before,
                Files.readString(complete.resolve(JobSummaryWriter.FILE_NAME)));
        assertThat(failed.resolve("run.pdf")).as("an already failed job keeps its files").exists();
        assertThat(bare.resolve("run.pdf")).as("killed before its first save: left").exists();
        assertThat(error).doesNotExist();
    }

    @Test
    public void anUnreadableJobFileDoesNotStopTheOthers() throws Exception {
        Path work = folder.newFolder("work").toPath();
        Path error = folder.getRoot().toPath().resolve("error");
        Path broken = Files.createDirectories(work.resolve("a-broken"));
        Files.writeString(broken.resolve(JobSummaryWriter.FILE_NAME), "{ not json");
        Path dir = leftBehind(work, "b-left", JobState.PROCESSING, "split");

        new FileStartupReconciler(work, error, TickingClock.oneSecondTicks()).run();

        assertEquals("state", JobState.ERROR,
                JobSummaryWriter.read(dir.resolve(JobSummaryWriter.FILE_NAME)).state());
    }

    @Test
    public void aMissingWorkFolderIsNothingToDo() throws Exception {
        Path root = folder.getRoot().toPath();

        new FileStartupReconciler(root.resolve("work"), root.resolve("error"),
                TickingClock.oneSecondTicks()).run();

        assertThat(root.resolve("error")).doesNotExist();
    }

    @Test
    public void onlyOneProcessHoldsTheWorkRootLock() throws Exception {
        Path work = folder.newFolder("work").toPath();

        try (WorkRootLock first = WorkRootLock.tryAcquire(work)) {
            assertThat(first).as("the first process gets it").isNotNull();
            assertThat(WorkRootLock.tryAcquire(work)).as("a second one doesn't").isNull();
        }
        try (WorkRootLock again = WorkRootLock.tryAcquire(work)) {
            assertThat(again).as("released when closed").isNotNull();
        }
    }
}
