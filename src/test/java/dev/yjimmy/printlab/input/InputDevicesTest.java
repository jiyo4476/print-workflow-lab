package dev.yjimmy.printlab.input;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import dev.yjimmy.printlab.testdata.StatementAfpGenerator;
import dev.yjimmy.printlab.testdata.StatementPdfGenerator;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TestWorkflows;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.Step;
import dev.yjimmy.printlab.workflow.StepRegistry;
import dev.yjimmy.printlab.workflow.WorkflowDefinition;
import dev.yjimmy.printlab.workflow.WorkflowEngine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Real input devices on temp folders, running the real workflows with output redirected. */
public class InputDevicesTest {

    private static final long WAIT_SECONDS = 30;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path root;
    private final BlockingQueue<Job> done = new LinkedBlockingQueue<>();
    private InputDevices devices;

    @Before
    public void setUp() {
        root = tmp.getRoot().toPath();
    }

    @After
    public void tearDown() throws Exception {
        if (devices != null) {
            devices.close(Duration.ofSeconds(WAIT_SECONDS));
        }
    }

    private InputDevice device(String name, String glob, String workflow) {
        return new InputDevice(name, root.resolve("hot").resolve(name), glob,
                Path.of("workflows", workflow + ".yaml"));
    }

    private void start(InputDevice... list) throws Exception {
        create(list);
        devices.start();
    }

    private void create(InputDevice... list) throws Exception {
        // Each workflow file is loaded with its WriteOutput redirected into the temp folder.
        devices = new InputDevices(List.of(list), file -> TestWorkflows.load(
                file.getFileName().toString().replace(".yaml", ""), root.resolve("output")),
                StepRegistry.withBuiltIns(), root.resolve("work"), root.resolve("error"),
                TickingClock.oneSecondTicks(), done::add,
                Duration.ofMillis(10), Duration.ofMillis(100));
    }

    /** A path in a staging folder, where an input is written before it's dropped. */
    private Path staged(String name) throws Exception {
        return Files.createDirectories(root.resolve("staging")).resolve(name);
    }

    /** Moves a finished file into a hot folder in one step, as a copy tool would rename it. */
    private static void drop(Path file, Path folder) throws Exception {
        Files.move(file, Files.createDirectories(folder).resolve(file.getFileName()),
                StandardCopyOption.ATOMIC_MOVE);
    }

    /** Waits for {@code count} jobs to finish, keyed by input file name. */
    private Map<String, Job> awaitJobs(int count) throws InterruptedException {
        Map<String, Job> jobs = new HashMap<>();
        for (int i = 0; i < count; i++) {
            Job job = done.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("job " + (i + 1) + " of " + count + " finished in time", job);
            jobs.put(job.inputFile().getFileName().toString(), job);
        }
        return jobs;
    }

    @Test
    public void pdfAndAfpDroppedInTheirFoldersRunTheirWorkflows() throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        InputDevice afp = device("afp-statements", "*.afp", "statements-afp");
        start(pdf, afp);

        Path pdfFile = staged("run.pdf");
        new StatementPdfGenerator(42).generate(5, pdfFile);
        drop(pdfFile, pdf.folder());
        Path afpFile = staged("run.afp");
        new StatementAfpGenerator(42).generate(4, afpFile);
        drop(afpFile, afp.folder());

        Map<String, Job> jobs = awaitJobs(2);
        Job pdfJob = jobs.get("run.pdf");
        Job afpJob = jobs.get("run.afp");
        assertEquals(pdfJob.errorMessage(), JobState.COMPLETE, pdfJob.state());
        assertEquals(afpJob.errorMessage(), JobState.COMPLETE, afpJob.state());
        assertEquals("pdf documents", 5, pdfJob.documents().size());
        assertEquals("afp documents", 4, afpJob.documents().size());
        assertThat(pdfJob.documents()).allSatisfy(d -> assertEquals("format", "pdf", d.property("format")));
        assertThat(afpJob.documents()).allSatisfy(d -> assertEquals("format", "afp", d.property("format")));
    }

    @Test
    public void jobRecordsItsInputDevice() throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        start(pdf);

        Path file = staged("run.pdf");
        new StatementPdfGenerator(42).generate(2, file);
        drop(file, pdf.folder());

        Job job = awaitJobs(1).get("run.pdf");
        assertEquals("inputDevice", "pdf-statements", job.properties().get("inputDevice"));
    }

    @Test
    public void jobTicketTravelsWithItsInputOnAnyDevice() throws Exception {
        InputDevice afp = device("afp-statements", "*.afp", "statements-afp");
        start(afp);
        Path folder = Files.createDirectories(afp.folder());

        // The ticket goes in first; it tries to change the device, which a ticket can't.
        Files.writeString(folder.resolve("run.afp.jobprops"),
                "customer=ACME Bank\ninputDevice=somewhere-else\n");
        Path file = staged("run.afp");
        new StatementAfpGenerator(42).generate(3, file);
        drop(file, folder);

        Job job = awaitJobs(1).get("run.afp");
        assertEquals(job.errorMessage(), JobState.COMPLETE, job.state());
        assertEquals("customer", "ACME Bank", job.properties().get("customer"));
        assertEquals("inputDevice", "afp-statements", job.properties().get("inputDevice"));
        assertThat(folder.resolve("run.afp.jobprops")).as("ticket left the hot folder")
                .doesNotExist();
    }

    @Test
    public void aDeviceWhoseWatcherFailsStartsAgainAndPicksUpFiles() throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        // A file where the folder should be: the watcher can't create the folder, so it fails.
        Files.createDirectories(pdf.folder().getParent());
        Files.writeString(pdf.folder(), "not a folder");
        BlockingQueue<InputDevice> failures = new LinkedBlockingQueue<>();
        create(pdf);
        devices.onWatcherFailed(failures::add);
        devices.start();
        assertNotNull("the watcher failed", failures.poll(WAIT_SECONDS, TimeUnit.SECONDS));

        Files.delete(pdf.folder());
        Path file = staged("run.pdf");
        new StatementPdfGenerator(42).generate(2, file);
        drop(file, pdf.folder());

        Job job = awaitJobs(1).get("run.pdf");
        assertEquals(job.errorMessage(), JobState.COMPLETE, job.state());
    }

    @Test
    public void aFileClaimedWhileStoppingGoesBackToItsFolder() throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        create(pdf);
        devices.close(Duration.ofSeconds(WAIT_SECONDS));
        Path folder = Files.createDirectories(pdf.folder());
        Files.writeString(folder.resolve("run.pdf.jobprops"), "customer=ACME Bank");
        Path file = Files.writeString(folder.resolve("run.pdf"), "pdf");

        devices.receive("pdf-statements", file);

        assertThat(file).as("input back in the hot folder").exists();
        assertThat(folder.resolve("run.pdf.jobprops")).as("ticket back too").exists();
        try (var left = Files.list(root.resolve("work"))) {
            assertThat(left).as("job folders left in work/").isEmpty();
        }
        assertThat(done).as("jobs run").isEmpty();
    }

    /** Devices whose only step sleeps until interrupted, so later jobs stay queued. */
    private InputDevice stuckDevice(CountDownLatch started) throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        StepRegistry registry = new StepRegistry();
        registry.register("Sleep", params -> job -> {
            started.countDown();
            new CountDownLatch(1).await();
        });
        devices = new InputDevices(List.of(pdf),
                file -> TestWorkflows.of(TestWorkflows.step("sleep", "Sleep")), registry,
                root.resolve("work"), root.resolve("error"), TickingClock.oneSecondTicks(),
                done::add, Duration.ofMillis(10), Duration.ofMillis(100));
        Files.createDirectories(pdf.folder());
        return pdf;
    }

    @Test
    public void jobsStillQueuedAtCloseGoBackToTheirFolder() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        InputDevice pdf = stuckDevice(started);
        devices.receive("pdf-statements", Files.writeString(pdf.folder().resolve("a.pdf"), "a"));
        Files.writeString(pdf.folder().resolve("b.pdf.jobprops"), "customer=ACME Bank");
        devices.receive("pdf-statements", Files.writeString(pdf.folder().resolve("b.pdf"), "b"));
        devices.receive("pdf-statements", Files.writeString(pdf.folder().resolve("c.pdf"), "c"));
        assertThat(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

        devices.close(Duration.ofMillis(50));

        assertThat(pdf.folder().resolve("b.pdf")).exists();
        assertThat(pdf.folder().resolve("b.pdf.jobprops")).exists();
        assertThat(pdf.folder().resolve("c.pdf")).exists();
        assertThat(pdf.folder().resolve("a.pdf")).as("the running job failed").doesNotExist();
        try (var left = Files.list(root.resolve("work"))) {
            assertThat(left).as("only the job that ran keeps a work folder").hasSize(1);
        }
    }

    @Test
    public void aSubmittedJobStillQueuedAtCloseFailsIntoTheErrorFolder() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        InputDevice pdf = stuckDevice(started);
        devices.receive("pdf-statements", Files.writeString(pdf.folder().resolve("a.pdf"), "a"));
        assertThat(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        Job queued = job();
        CountDownLatch finished = new CountDownLatch(1);
        devices.submit(queued, new WorkflowEngine(
                TestWorkflows.of(TestWorkflows.step("sleep", "Sleep")), sleepless(),
                root.resolve("error"), TickingClock.oneSecondTicks()), finished::countDown);

        devices.close(Duration.ofMillis(50));

        assertEquals("state", JobState.ERROR, queued.state());
        // A submitted job has no step or device recorded, so a retry of it would be refused.
        assertThat(queued.errorMessage()).contains("stopped before")
                .contains("reprint the documents again").doesNotContain("retry");
        assertThat(root.resolve("error").resolve(queued.id()).resolve("error.txt")).exists();
        assertEquals("done ran", 0, finished.getCount());
        assertThat(done).as("jobs reported done").contains(queued);
    }

    private static StepRegistry sleepless() {
        StepRegistry registry = new StepRegistry();
        registry.register("Sleep", params -> job -> { });
        return registry;
    }

    @Test
    public void unparseableWorkflowFailsAtStartupNamingTheDevice() throws Exception {
        Path broken = Files.writeString(root.resolve("broken.yaml"), """
                name: broken
                notAKey: 1
                """);
        InputDevice device = new InputDevice("bad", root.resolve("hot/bad"), "*.pdf", broken);

        IOException e = assertThrows(IOException.class,
                () -> new InputDevices(List.of(device),
                        WorkflowDefinition::load,
                        StepRegistry.withBuiltIns(), root.resolve("work"), root.resolve("error"),
                        TickingClock.oneSecondTicks(), job -> { }));

        assertThat(e.getMessage()).startsWith("Input device 'bad', workflow ")
                .contains("notAKey");
    }

    @Test
    public void noDevicesFailsAtStartup() {
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new InputDevices(List.of(), WorkflowDefinition::load,
                        StepRegistry.withBuiltIns(), root.resolve("work"), root.resolve("error"),
                        TickingClock.oneSecondTicks(), job -> { })).getMessage())
                .isEqualTo("There are no input devices to run");
    }

    @Test
    public void badWorkflowFailsAtStartupNamingTheDevice() throws Exception {
        Path broken = Files.writeString(root.resolve("broken.yaml"), """
                name: broken
                phases:
                  prepare:
                    - { name: x, type: NoSuchStep }
                """);
        InputDevice device = new InputDevice("bad", root.resolve("hot/bad"), "*.pdf", broken);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new InputDevices(List.of(device),
                        WorkflowDefinition::load,
                        StepRegistry.withBuiltIns(), root.resolve("work"), root.resolve("error"),
                        TickingClock.oneSecondTicks(), job -> { }));

        assertThat(e.getMessage()).startsWith("Input device 'bad', workflow ")
                .contains("Unknown step type 'NoSuchStep'");
    }

    @Test
    public void devicesSharingAFolderFailAtStartup() {
        InputDevice a = new InputDevice("a", root.resolve("hot"), "*.pdf",
                Path.of("workflows/statements.yaml"));
        InputDevice b = new InputDevice("b", root.resolve("hot"), "*.afp",
                Path.of("workflows/statements-afp.yaml"));

        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new InputDevices(List.of(a, b),
                        WorkflowDefinition::load,
                        StepRegistry.withBuiltIns(), root.resolve("work"), root.resolve("error"),
                        TickingClock.oneSecondTicks(), job -> { })).getMessage())
                .contains("both use the folder");
    }

    @Test
    public void retryOnAnUnknownDeviceIsRefusedBeforeAnythingRuns() throws Exception {
        create(device("statements", "*.pdf", "statements"));

        assertThrows(IllegalArgumentException.class,
                () -> devices.checkRetry("no-such-device", "split-and-index"));
        assertThrows(IllegalArgumentException.class, () -> devices.retry(
                job(), "no-such-device", "split-and-index", () -> { }));
    }

    @Test
    public void closeWaitsForARunningJobWithinItsTimeout() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        StepRegistry registry = new StepRegistry();
        registry.register("Wait", params -> job -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            }
        });
        devices = new InputDevices(List.of(pdf),
                file -> TestWorkflows.of(TestWorkflows.step("wait", "Wait")), registry,
                root.resolve("work"), root.resolve("error"), TickingClock.oneSecondTicks(),
                done::add, Duration.ofMillis(10), Duration.ofMillis(100));
        Files.createDirectories(pdf.folder());
        devices.receive("pdf-statements", Files.writeString(pdf.folder().resolve("a.pdf"), "a"));
        assertThat(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

        Thread closer = new Thread(() -> {
            try {
                devices.close(Duration.ofSeconds(WAIT_SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "closer");
        closer.start();
        // Once close() waits (or returns), any interrupt of the job has already happened.
        awaitWaitingOrDone(closer);
        release.countDown();
        closer.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

        Job job = awaitJobs(1).get("a.pdf");
        assertThat(interrupted).as("the running job was interrupted").isFalse();
        assertEquals(job.errorMessage(), JobState.COMPLETE, job.state());
    }

    private static void awaitWaitingOrDone(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (thread.getState() != Thread.State.TIMED_WAITING && thread.isAlive()
                && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(thread.getState()).as(thread.getName() + " state")
                .isIn(Thread.State.TIMED_WAITING, Thread.State.TERMINATED);
    }

    /** A device whose workflow is a resumable step "again", then a step "once" that isn't. */
    private InputDevice retryDevice() throws Exception {
        InputDevice pdf = device("pdf-statements", "*.pdf", "statements");
        StepRegistry registry = new StepRegistry();
        registry.register("Again", params -> new Step() {
            @Override
            public void execute(Job job) {
            }

            @Override
            public boolean resumable() {
                return true;
            }
        });
        registry.register("Once", params -> job -> { });
        devices = new InputDevices(List.of(pdf), file -> TestWorkflows.of(
                TestWorkflows.step("again", "Again"), TestWorkflows.step("once", "Once")),
                registry, root.resolve("work"), root.resolve("error"),
                TickingClock.oneSecondTicks(), done::add, Duration.ofMillis(10),
                Duration.ofMillis(100));
        return pdf;
    }

    @Test
    public void aRetryRunsItsDoneCallbackOnceTheJobHasFinished() throws Exception {
        retryDevice();
        Job job = job();
        BlockingQueue<JobState> stateWhenDone = new LinkedBlockingQueue<>();

        devices.retry(job, "pdf-statements", "again", () -> stateWhenDone.add(job.state()));

        assertEquals("the job's state when its retry was done", JobState.COMPLETE,
                stateWhenDone.poll(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    public void retryFromAStepThatCannotRunAgainIsRefusedBeforeItIsQueued() throws Exception {
        retryDevice();
        Job job = job();
        CountDownLatch finished = new CountDownLatch(1);

        assertThrows(IllegalStateException.class, () -> devices.checkRetry("pdf-statements", "once"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> devices.retry(job, "pdf-statements", "once", finished::countDown));

        assertThat(e).hasMessageContaining("step 'once' cannot be run again on its own");
        devices.checkRetry("pdf-statements", "again");
        devices.close(Duration.ofSeconds(WAIT_SECONDS));
        assertEquals("retries run", 1, finished.getCount());
        assertThat(done).as("jobs run").isEmpty();
    }

    /** A job that is not running: nothing is queued for it in these tests. */
    private Job job() throws Exception {
        Path input = Files.writeString(root.resolve("unused.pdf"), "x");
        return TestJobs.newJob(root, input);
    }
}
