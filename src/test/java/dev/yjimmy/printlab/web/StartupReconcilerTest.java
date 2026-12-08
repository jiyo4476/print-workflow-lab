package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.yjimmy.printlab.store.JdbcJobStore;
import dev.yjimmy.printlab.testsupport.TestDatabases;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.Phase;
import dev.yjimmy.printlab.workflow.StepOutcome;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class StartupReconcilerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void jobsLeftUnfinishedHereAreFailedAndTheirInputsMovedToTheErrorFolder() throws Exception {
        JdbcJobStore jobs = new JdbcJobStore(TestDatabases.fresh(), TickingClock.oneSecondTicks());
        Path work = folder.newFolder("work").toPath();
        Path errors = folder.newFolder("error").toPath();
        save(jobs, work, "running", JobState.PROCESSING, "split", true);
        save(jobs, work, "queued", JobState.RECEIVED, null, true);
        save(jobs, work, "elsewhere", JobState.PROCESSING, "split", false);
        save(jobs, work, "done", JobState.COMPLETE, null, true);

        new StartupReconciler(jobs, work, errors, TickingClock.oneSecondTicks()).run();

        JobSummary running = jobs.findJob("running").orElseThrow().summary();
        assertThat(running.state()).isEqualTo(JobState.ERROR);
        assertThat(running.currentStep()).isEqualTo("split");
        assertThat(running.errorMessage()).contains("the app stopped");
        assertThat(errors.resolve("running").resolve("in.pdf")).exists();
        assertThat(errors.resolve("running").resolve("error.txt")).exists();
        assertThat(jobs.findJob("queued").orElseThrow().summary().state()).isEqualTo(JobState.ERROR);
        assertThat(jobs.findJob("elsewhere").orElseThrow().summary().state())
                .as("no work folder here: it may be another instance's job")
                .isEqualTo(JobState.PROCESSING);
        assertThat(jobs.findJob("done").orElseThrow().summary().state()).isEqualTo(JobState.COMPLETE);
    }

    @Test
    public void theMessageOnlySuggestsWhatCanBeDone() throws Exception {
        JdbcJobStore jobs = new JdbcJobStore(TestDatabases.fresh(), TickingClock.oneSecondTicks());
        Path work = folder.newFolder("work").toPath();
        save(jobs, work, "dropped", JobState.PROCESSING, "split", true,
                Map.of("inputDevice", "default"));
        save(jobs, work, "unstarted", JobState.RECEIVED, null, true,
                Map.of("inputDevice", "default"));
        save(jobs, work, "reprint", JobState.PROCESSING, "write", true,
                Map.of("parentJobId", "dropped"));

        new StartupReconciler(jobs, work, folder.newFolder("error").toPath(),
                TickingClock.oneSecondTicks()).run();

        assertThat(message(jobs, "dropped")).endsWith("; retry it or resubmit the input");
        assertThat(message(jobs, "unstarted")).endsWith("; resubmit the input");
        assertThat(message(jobs, "reprint")).endsWith("; reprint the documents again");
    }

    @Test
    public void moreThanAPageOfUnfinishedJobsAreAllFailed() throws Exception {
        JdbcJobStore jobs = new JdbcJobStore(TestDatabases.fresh(), TickingClock.oneSecondTicks());
        Path work = folder.newFolder("work").toPath();
        int count = 201; // a page is 200
        for (int i = 0; i < count; i++) {
            save(jobs, work, "job" + i, JobState.PROCESSING, "split", true);
        }
        StartupReconciler reconciler = new StartupReconciler(jobs, work,
                folder.newFolder("error").toPath(), TickingClock.oneSecondTicks());

        // On its own thread, so a paging loop that never ends fails the test instead of hanging it.
        Thread run = new Thread(reconciler::run, "reconciler");
        run.setDaemon(true);
        run.start();
        run.join(TimeUnit.SECONDS.toMillis(60));

        assertThat(run.isAlive()).as("still paging").isFalse();
        assertThat(jobs.listByState(JobState.PROCESSING, 10, 0)).as("left processing").isEmpty();
        assertThat(jobs.listByState(JobState.ERROR, count + 1, 0)).hasSize(count);
    }

    @Test
    public void jobIsFailedEvenIfTheErrorFolderCannotBeWritten() throws Exception {
        JdbcJobStore jobs = new JdbcJobStore(TestDatabases.fresh(), TickingClock.oneSecondTicks());
        Path work = folder.newFolder("work").toPath();
        Path errors = folder.newFolder("error").toPath();
        save(jobs, work, "blocked", JobState.PROCESSING, "split", true,
                Map.of("inputDevice", "default"));
        Files.writeString(errors.resolve("blocked"), "blocks creation of the error folder");
        StartupReconciler reconciler =
                new StartupReconciler(jobs, work, errors, TickingClock.oneSecondTicks());

        reconciler.run();
        reconciler.run();

        JobSummary failed = jobs.findJob("blocked").orElseThrow().summary();
        assertThat(failed.state()).isEqualTo(JobState.ERROR);
        assertThat(failed.currentStep()).isEqualTo("split");
        assertThat(failed.steps()).singleElement().satisfies(step -> {
            assertThat(step.name()).isEqualTo("split");
            assertThat(step.outcome()).isEqualTo(StepOutcome.FAILED);
        });
        assertThat(work.resolve("blocked/in.pdf")).hasContent("x");
    }

    private static String message(JdbcJobStore jobs, String id) throws Exception {
        return jobs.findJob(id).orElseThrow().summary().errorMessage();
    }

    private static void save(JdbcJobStore jobs, Path work, String id, JobState state, String step,
            boolean workFolder) throws Exception {
        save(jobs, work, id, state, step, workFolder, Map.of());
    }

    private static void save(JdbcJobStore jobs, Path work, String id, JobState state, String step,
            boolean workFolder, Map<String, String> more) throws Exception {
        Map<String, String> properties = new HashMap<>(more);
        properties.put("inputFileName", "in.pdf");
        Path workDir = work.resolve(id);
        if (workFolder) {
            Files.createDirectories(workDir);
            Files.writeString(workDir.resolve("in.pdf"), "x");
        }
        jobs.save(Job.restore(id, workDir.resolve("in.pdf"), workDir, properties,
                List.of(), List.of(), state, Phase.PREPARE, step, null));
    }
}
