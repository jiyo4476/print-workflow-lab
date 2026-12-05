package dev.yjimmy.printlab.input;

import dev.yjimmy.printlab.workflow.FileJobStore;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobStore;
import dev.yjimmy.printlab.workflow.StepRegistry;
import dev.yjimmy.printlab.workflow.WorkflowDefinition;
import dev.yjimmy.printlab.workflow.WorkflowEngine;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a set of input devices: one {@link HotFolderWatcher} per device, each on its own thread,
 * all handing jobs to one shared executor that runs them one at a time.
 *
 * <p>Every device's workflow is loaded and its {@link WorkflowEngine} built in the constructor,
 * so a bad workflow stops startup before any folder is watched. A file a device picks up is
 * claimed on the watcher's thread ({@link JobIntake}, which records the device as the
 * {@code inputDevice} job property) and then queued for the job executor. A watcher that fails
 * is restarted after the rescan interval.
 */
public final class InputDevices implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(InputDevices.class);

    /** Loads a device's workflow file; tests swap in one that redirects output. */
    @FunctionalInterface
    public interface WorkflowLoader {
        WorkflowDefinition load(Path workflowFile) throws IOException;
    }

    private record Running(InputDevice device, WorkflowEngine engine) {}

    /**
     * A job waiting its turn on the job thread. {@link #close} reads these back from the
     * executor, so a job that never ran isn't lost.
     *
     * @param resumeFrom the step a retry starts at, or null to run from the start
     * @param folder the hot folder the input was claimed from, or null if there's none
     */
    private final class Queued implements Runnable {
        private final WorkflowEngine engine;
        private final Job job;
        private final String resumeFrom;
        private final Path folder;
        private final Runnable done;

        Queued(WorkflowEngine engine, Job job, String resumeFrom, Path folder, Runnable done) {
            this.engine = engine;
            this.job = job;
            this.resumeFrom = resumeFrom;
            this.folder = folder;
            this.done = done;
        }

        @Override
        public void run() {
            try {
                process(engine, job, resumeFrom);
            } finally {
                done.run();
            }
        }

        /** Called instead of {@link #run} when the app stops first. */
        void drop() {
            if (folder != null) {
                try {
                    intake.unclaim(job, folder);
                    log.info("{}: stopping, so {} went back to {}", job.id(),
                            job.inputFile().getFileName(), folder);
                    return;
                } catch (IOException e) {
                    log.error("{}: stopping, and {} could not be put back: {}", job.id(),
                            job.inputFile().getFileName(), e.toString());
                }
            }
            // Only what can actually be done: a retry needs a step, so only a queued retry has
            // one; a job with no hot folder and no step was submitted by a reprint.
            String next = resumeFrom != null ? "retry the job or resubmit the input"
                    : folder != null ? "resubmit the input" : "reprint the documents again";
            try {
                engine.abandon(job, resumeFrom, "the app stopped before the job ran; " + next);
                onJobDone.accept(job);
            } finally {
                done.run();
            }
        }
    }

    private final List<Running> devices = new ArrayList<>();
    private final JobIntake intake;
    private final Consumer<Job> onJobDone;
    private final Duration stableCheck;
    private final Duration rescanInterval;
    private final ExecutorService jobs = Executors.newSingleThreadExecutor(
            runnable -> new Thread(runnable, "jobs"));
    private ExecutorService watchers;
    private volatile Consumer<InputDevice> onWatcherFailed = device -> { };

    /**
     * Saves each job as {@code work/<jobId>/job.json}.
     *
     * @param onJobDone called on the job thread after each job finishes, complete or not
     */
    public InputDevices(List<InputDevice> devices, WorkflowLoader loader, StepRegistry registry,
            Path workRoot, Path errorDir, Clock clock, Consumer<Job> onJobDone)
            throws IOException {
        this(devices, loader, registry, workRoot, errorDir, clock, onJobDone, new FileJobStore());
    }

    /**
     * @param store where every job is saved after each step (see {@link JobStore})
     * @param onJobDone called on the job thread after each job finishes, complete or not
     */
    public InputDevices(List<InputDevice> devices, WorkflowLoader loader, StepRegistry registry,
            Path workRoot, Path errorDir, Clock clock, Consumer<Job> onJobDone, JobStore store)
            throws IOException {
        this(devices, loader, registry, workRoot, errorDir, clock, onJobDone, store,
                HotFolderWatcher.STABLE_CHECK, HotFolderWatcher.RESCAN_INTERVAL);
    }

    InputDevices(List<InputDevice> devices, WorkflowLoader loader, StepRegistry registry,
            Path workRoot, Path errorDir, Clock clock, Consumer<Job> onJobDone,
            Duration stableCheck, Duration rescanInterval) throws IOException {
        this(devices, loader, registry, workRoot, errorDir, clock, onJobDone, new FileJobStore(),
                stableCheck, rescanInterval);
    }

    InputDevices(List<InputDevice> devices, WorkflowLoader loader, StepRegistry registry,
            Path workRoot, Path errorDir, Clock clock, Consumer<Job> onJobDone, JobStore store,
            Duration stableCheck, Duration rescanInterval) throws IOException {
        if (devices.isEmpty()) {
            throw new IllegalArgumentException("There are no input devices to run");
        }
        InputDeviceConfig.validate(devices);
        for (InputDevice device : devices) {
            WorkflowEngine engine;
            try {
                engine = new WorkflowEngine(loader.load(device.workflow()), registry, errorDir,
                        clock, store);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(where(device) + e.getMessage(), e);
            } catch (IOException e) {
                // A workflow that isn't valid YAML, or has an unknown key.
                throw new IOException(where(device) + e.getMessage(), e);
            }
            this.devices.add(new Running(device, engine));
        }
        this.intake = new JobIntake(workRoot);
        this.onJobDone = onJobDone;
        this.stableCheck = stableCheck;
        this.rescanInterval = rescanInterval;
    }

    private static String where(InputDevice device) {
        return "Input device '" + device.name() + "', workflow " + device.workflow() + ": ";
    }

    /** Starts watching every device's folder; returns at once. */
    public synchronized void start() {
        if (watchers != null) {
            throw new IllegalStateException("already started");
        }
        watchers = Executors.newFixedThreadPool(devices.size(),
                runnable -> new Thread(runnable, "input-device"));
        for (Running running : devices) {
            watchers.execute(() -> watch(running));
        }
    }

    /**
     * Watches one device's folder until the thread is interrupted. A watcher that fails (the
     * folder deleted, unreadable, or not creatable) is started again after the rescan interval,
     * so one bad folder never stops its device for good.
     */
    private void watch(Running running) {
        InputDevice device = running.device();
        Thread.currentThread().setName("input-device-" + device.name());
        HotFolderWatcher watcher = null;
        String lastProblem = null;
        while (true) {
            try {
                if (watcher == null) {
                    watcher = new HotFolderWatcher(device.folder(), device.glob(),
                            file -> receive(running, file), stableCheck, rescanInterval);
                }
                watcher.watch();
                return; // watch() only ends by throwing
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException e) {
                // Log a problem once, not on every retry; a different one is logged again.
                String problem = e.toString();
                if (!problem.equals(lastProblem)) {
                    log.error("Input device '{}' stopped watching {}; retrying every {}s: {}",
                            device.name(), device.folder().toAbsolutePath(),
                            rescanInterval.toSeconds(), problem);
                } else {
                    log.debug("Input device '{}' still can't watch: {}", device.name(), problem);
                }
                lastProblem = problem;
                onWatcherFailed.accept(device);
            }
            try {
                Thread.sleep(rescanInterval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * The watcher's handler: claims {@code file} on the watcher's thread, before returning (if
     * the move fails, the file is still in the folder and the watcher retries it), then queues
     * the job. If the job queue has been closed (the app is stopping), the claim is undone so the
     * file is picked up on the next start instead of being stranded in {@code work/}.
     */
    private void receive(Running running, Path file) throws IOException {
        InputDevice device = running.device();
        Job job = intake.claim(file, device.name());
        log.info("{} received {} from input device '{}'", job.id(), file.getFileName(),
                device.name());
        try {
            // execute, not submit: submit would park anything thrown in a Future nobody reads.
            jobs.execute(new Queued(running.engine(), job, null, file.getParent(), () -> { }));
        } catch (RejectedExecutionException stopping) {
            try {
                intake.unclaim(job, file.getParent());
                log.info("{}: stopping, so {} went back to {}", job.id(), file.getFileName(),
                        file.getParent());
            } catch (IOException e) {
                log.error("{}: stopping, and {} could not be put back; its files are in {}: {}",
                        job.id(), file.getFileName(), job.workDir().toAbsolutePath(),
                        e.toString());
            }
        }
    }

    /** {@link #receive(Running, Path)} for the named device, for tests. */
    void receive(String deviceName, Path file) throws IOException {
        receive(devices.stream().filter(r -> r.device().name().equals(deviceName)).findFirst()
                .orElseThrow(), file);
    }

    /** Tests: called on the watcher's thread each time a device's watcher fails. */
    void onWatcherFailed(Consumer<InputDevice> listener) {
        onWatcherFailed = listener;
    }

    /**
     * Says whether a job that ran on {@code deviceName} can be retried from {@code step} (PRD-15),
     * without queueing anything.
     *
     * @throws IllegalArgumentException if there is no such device
     * @throws IllegalStateException if the device's workflow can't run that step again
     */
    public void checkRetry(String deviceName, String step) {
        engineFor(deviceName).checkCanResume(step);
    }

    /**
     * Queues a failed job to run again from {@code step} on the job thread, after the one-at-a-
     * time queue reaches it. {@code done} runs on that thread once the retry has finished, so
     * the caller can stop refusing a second retry of the job.
     *
     * @throws IllegalStateException if the app is stopping, or the step can't be resumed
     */
    public void retry(Job job, String deviceName, String step, Runnable done) {
        WorkflowEngine engine = engineFor(deviceName);
        engine.checkCanResume(step);
        queue(engine, job, step, done, "the retry");
    }

    /**
     * Queues a job that was built outside the hot folders (a reprint, PRD-15) to run through
     * {@code engine} on the shared job queue, so it runs one at a time with the other jobs.
     * {@code done} runs on the job thread once the job has finished.
     *
     * @throws IllegalStateException if the app is stopping
     */
    public void submit(Job job, WorkflowEngine engine, Runnable done) {
        queue(engine, job, null, done, "the job");
    }

    /** Queues a job, or resumes it from {@code resumeFrom} when that is set. */
    private void queue(WorkflowEngine engine, Job job, String resumeFrom, Runnable done,
            String what) {
        try {
            jobs.execute(new Queued(engine, job, resumeFrom, null, done));
        } catch (RejectedExecutionException stopping) {
            throw new IllegalStateException("the app is stopping and can't start " + what,
                    stopping);
        }
    }

    private WorkflowEngine engineFor(String deviceName) {
        return devices.stream().filter(r -> r.device().name().equals(deviceName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("there is no input device named '"
                        + deviceName + "'")).engine();
    }

    /** Runs the job, or, when {@code resumeFrom} is set, runs it again from that step. */
    private void process(WorkflowEngine engine, Job job, String resumeFrom) {
        try {
            if (resumeFrom == null) {
                engine.run(job);
            } else {
                engine.resume(job, resumeFrom);
            }
        } catch (RuntimeException e) {
            // The engine fails jobs cleanly for step errors; this is for a bug in the engine.
            log.error("{} stopped unexpectedly; its files are in {}", job,
                    job.workDir().toAbsolutePath(), e);
        } catch (Error e) {
            // OutOfMemoryError and the like: say where the job's files are, then let it escape.
            // The executor starts a fresh thread for the next job.
            log.error("{} stopped unexpectedly; its files are in {}", job,
                    job.workDir().toAbsolutePath());
            throw e;
        } finally {
            onJobDone.accept(job);
        }
    }

    /** The devices, in config order. */
    public List<InputDevice> devices() {
        return devices.stream().map(Running::device).toList();
    }

    /**
     * Stops watching (a file claimed after this goes back to its folder), then waits for the
     * claimed jobs to finish. Both waits share {@code timeout}. A job still running after that is
     * interrupted, which fails it into the error folder to be resubmitted; it gets up to
     * {@link #INTERRUPT_GRACE} more to do that. Jobs still queued then never run: a file from a
     * hot folder goes back to it, and a retry or reprint fails into the error folder.
     */
    public synchronized void close(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        if (watchers != null) {
            watchers.shutdownNow();
            if (!watchers.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS)) {
                // A watcher still in a claim: once the job queue is closed, receive() puts its
                // file back in the folder instead of queueing it.
                log.warn("An input device is still claiming a file; closing the job queue anyway");
            }
        }
        jobs.shutdown();
        if (!jobs.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS)) {
            List<Runnable> queued = jobs.shutdownNow();
            try {
                jobs.awaitTermination(INTERRUPT_GRACE.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                queued.forEach(InputDevices::drop);
            }
        }
    }

    /** Drops one queued job; a problem with it must not stop the others being dropped. */
    private static void drop(Runnable task) {
        if (task instanceof Queued queued) {
            try {
                queued.drop();
            } catch (RuntimeException e) {
                log.error("{} could not be dropped cleanly; its files are in {}", queued.job,
                        queued.job.workDir().toAbsolutePath(), e);
            }
        }
    }

    /**
     * How long an interrupted job gets to fail itself into the error folder. A save already
     * running can't be interrupted and has to finish first; one of 20,000 documents took up to
     * 9 s on PostgreSQL.
     */
    static final Duration INTERRUPT_GRACE = Duration.ofSeconds(15);

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    /** {@link #close(Duration)} with a one-minute timeout. */
    @Override
    public void close() throws InterruptedException {
        close(Duration.ofMinutes(1));
    }
}
