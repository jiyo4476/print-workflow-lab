package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.yjimmy.printlab.store.Database;
import dev.yjimmy.printlab.store.JdbcJobStore;
import dev.yjimmy.printlab.testsupport.TestDatabases;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.Phase;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.JobSummaryWriter;
import dev.yjimmy.printlab.workflow.WorkRootLock;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Clock;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WorkflowContextListenerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private TomcatTestServer server;

    @After
    public void stop() throws Exception {
        if (server != null) {
            server.close();
        }
    }

    @Test
    public void startsWatcherOnStartupAndStopsItOnShutdown() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        WorkflowContextListener listener = new WorkflowContextListener(
                Map.of("PRINTLAB_HOME", home.toString())::get, job -> { });
        server = new TomcatTestServer(folder.getRoot().toPath()).listener(listener).start();
        List<Thread> watchers = inputDeviceThreads();

        assertThat(watchers).isNotEmpty().allMatch(Thread::isAlive);

        server.close();
        server = null;
        for (Thread watcher : watchers) {
            watcher.join(TimeUnit.SECONDS.toMillis(10));
        }
        assertThat(watchers).noneMatch(Thread::isAlive);
    }

    @Test
    public void fileDroppedInHotFolderBecomesAJobVisibleInApi() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        Database db = TestDatabases.fresh();
        CountDownLatch jobDone = new CountDownLatch(1);
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, job -> jobDone.countDown());
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("jobs", new JobsServlet(), "/api/jobs/*")
                .start();

        Files.writeString(home.resolve("hotfolder").resolve("statement.txt"), "x");

        assertThat(jobDone.await(60, TimeUnit.SECONDS)).isTrue();
        JsonNode jobs = ApiJson.MAPPER.readTree(get("/api/jobs").body());
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).get("state").asText()).isEqualTo("COMPLETE");
        assertThat(jobs.get(0).get("properties").get("inputDevice").asText())
                .isEqualTo("statements");
    }

    @Test
    public void failedJobIsRetriedThroughTheApiOnTheDeviceThread() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        Path hot = home.resolve("hotfolder");
        Database db = TestDatabases.fresh();
        BlockingQueue<Job> done = new LinkedBlockingQueue<>();
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, done::add);
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("jobs", new JobsServlet(), "/api/jobs/*")
                .start();
        // A ticket line with no '=' fails the job's first step.
        Files.writeString(hot.resolve("statement.txt.jobprops"), "not a property line\n");
        Files.writeString(hot.resolve("statement.txt"), "x");

        Job failed = done.poll(60, TimeUnit.SECONDS);
        assertThat(failed).isNotNull();
        String id = failed.id();
        assertThat(ApiJson.MAPPER.readTree(get("/api/jobs/" + id).body()).get("state").asText())
                .isEqualTo("ERROR");

        // The operator fixes the ticket in the error folder, then asks for a retry.
        Files.writeString(home.resolve("error").resolve(id).resolve("statement.txt.jobprops"),
                "statementNumber=7\n");
        var accepted = post("/api/jobs/" + id + "/retry", "");
        assertThat(accepted.statusCode()).isEqualTo(202);
        assertThat(accepted.body()).contains("\"step\":\"set-job-props\"");

        Job retried = done.poll(60, TimeUnit.SECONDS);
        assertThat(retried).isNotNull();
        JsonNode job = ApiJson.MAPPER.readTree(get("/api/jobs/" + id).body());
        assertThat(job.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(job.get("properties").get("statementNumber").asText()).isEqualTo("7");
        assertThat(job.get("steps").toString()).contains("RETRIED");
        assertThat(Files.exists(home.resolve("error").resolve(id))).isFalse();
    }

    @Test
    public void retryFromAStepThatCannotRunAgainIs409AndLeavesTheErrorFolder() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        Files.writeString(home.resolve("workflows").resolve("ok.yaml"), """
                name: ok
                description: A step a retry can't start at
                phases:
                  prepare:
                    - name: rename
                      type: MapProperties
                      params:
                        rename: { a: b }
                """);
        Database db = TestDatabases.fresh();
        Path errorFolder = Files.createDirectories(home.resolve("error").resolve("failed1"));
        Files.writeString(errorFolder.resolve("statement.txt"), "x");
        Files.writeString(errorFolder.resolve("error.txt"), "boom");
        Path workDir = home.resolve("work").resolve("failed1");
        new JdbcJobStore(db, Clock.systemUTC()).save(Job.restore("failed1",
                workDir.resolve("statement.txt"), workDir,
                Map.of("inputFileName", "statement.txt", "inputDevice", "statements"), List.of(),
                List.of(), JobState.ERROR, Phase.PREPARE, "rename", "boom"));
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, job -> { });
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("jobs", new JobsServlet(), "/api/jobs/*")
                .start();

        var response = post("/api/jobs/failed1/retry", "");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("step 'rename' cannot be run again on its own");
        assertThat(errorFolder.resolve("statement.txt")).as("input still in error/").exists();
        assertThat(errorFolder.resolve("error.txt")).as("error folder kept").exists();
        assertThat(workDir.resolve("statement.txt")).doesNotExist();
    }

    @Test
    public void reprintRunsThroughTheReprintWorkflowOnTheDeviceThread() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        Files.writeString(home.resolve("workflows").resolve("reprint.yaml"), """
                name: reprint
                description: Write documents again
                phases:
                  print:
                    - name: write-output
                      type: WriteOutput
                """);
        Database db = TestDatabases.fresh();
        JdbcJobStore store = new JdbcJobStore(db, Clock.systemUTC());
        // An earlier run: one statement in the statements queue, with its output file.
        Path written = home.resolve("output").resolve("parent1").resolve("statements");
        Files.createDirectories(written);
        Files.writeString(written.resolve("00001.pdf"), "statement");
        Job parent = Job.restore("parent1", home.resolve("in.pdf"),
                Files.createDirectories(home.resolve("work").resolve("parent1")),
                Map.of("inputFileName", "in.pdf"),
                List.of(new Document(1, written.resolve("00001.pdf"),
                        Map.of("format", "pdf", "queue", "statements"), 1)),
                List.of(), JobState.COMPLETE, Phase.COMPLETE, null, null);
        store.save(parent);
        long documentId = store.findStoredDocuments("parent1").get(0).id();

        BlockingQueue<Job> done = new LinkedBlockingQueue<>();
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, done::add);
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("jobs", new JobsServlet(), "/api/jobs/*")
                .servlet("documents", new DocumentsServlet(), "/api/documents/*")
                .start();

        var accepted = post("/api/documents/reprint", "{\"documentIds\": [" + documentId + "]}");

        assertThat(accepted.statusCode()).isEqualTo(201);
        String child = ApiJson.MAPPER.readTree(accepted.body()).get("jobId").asText();
        assertThat(done.poll(60, TimeUnit.SECONDS)).isNotNull();
        JsonNode job = ApiJson.MAPPER.readTree(get("/api/jobs/" + child).body());
        assertThat(job.get("state").asText()).isEqualTo("COMPLETE");
        assertThat(job.get("properties").get("parentJobId").asText()).isEqualTo("parent1");
        assertThat(Files.readString(home.resolve("output").resolve(child)
                .resolve("statements").resolve("00001.pdf"))).isEqualTo("statement");
    }

    @Test
    public void reprintIsUnavailableWithoutAReprintWorkflow() throws Exception {
        Path home = folder.newFolder("home").toPath();
        writeDevices(home, "*.txt");
        Database db = TestDatabases.fresh();
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, job -> { });
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("documents", new DocumentsServlet(), "/api/documents/*")
                .start();

        var response = post("/api/documents/reprint", "{\"documentIds\": [1]}");


        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("reprint.yaml");
    }

    @Test
    public void apiAnswers503WithoutDatabase() throws Exception {
        Path home = folder.newFolder("home").toPath();
        WorkflowContextListener listener = new WorkflowContextListener(
                Map.of("PRINTLAB_HOME", home.toString())::get, job -> { });
        server = new TomcatTestServer(folder.getRoot().toPath())
                .listener(listener)
                .servlet("jobs", new JobsServlet(), "/api/jobs/*")
                .start();

        var response = get("/api/jobs");

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("PRINTLAB_DB_URL");
    }

    @Test
    public void withADatabaseAJobLeftUnfinishedIsFailedAtStartup() throws Exception {
        Path home = folder.newFolder("home").toPath();
        Database db = TestDatabases.fresh();
        JdbcJobStore jobs = new JdbcJobStore(db, Clock.systemUTC());
        Path dir = leftUnfinished(home);
        jobs.save(Job.restore("j1", dir.resolve("run.pdf"), dir,
                Map.of("inputFileName", "run.pdf"), List.of(), List.of(), JobState.PROCESSING,
                Phase.PREPARE, "split", null));
        WorkflowContextListener listener = new WorkflowContextListener(Map.of(
                "PRINTLAB_HOME", home.toString(),
                "PRINTLAB_DB_URL", db.url(),
                "PRINTLAB_DB_USER", TestDatabases.user(),
                "PRINTLAB_DB_PASSWORD", TestDatabases.password())::get, job -> { });

        server = new TomcatTestServer(folder.getRoot().toPath()).listener(listener).start();

        assertThat(jobs.findJob("j1").orElseThrow().summary().state()).isEqualTo(JobState.ERROR);
        assertThat(home.resolve("error").resolve("j1").resolve("run.pdf")).exists();
    }

    @Test
    public void withoutADatabaseAJobLeftUnfinishedIsFailedAtStartup() throws Exception {
        Path home = folder.newFolder("home").toPath();
        Path dir = leftUnfinished(home);
        WorkflowContextListener listener = new WorkflowContextListener(
                Map.of("PRINTLAB_HOME", home.toString())::get, job -> { });

        server = new TomcatTestServer(folder.getRoot().toPath()).listener(listener).start();

        JobSummary saved = JobSummaryWriter.read(dir.resolve(JobSummaryWriter.FILE_NAME));
        assertThat(saved.state()).isEqualTo(JobState.ERROR);
        assertThat(home.resolve("error").resolve("j1").resolve("run.pdf")).exists();
    }

    @Test
    public void anUnfinishedJobIsLeftAloneWhileAnotherAppHoldsTheWorkFolder() throws Exception {
        Path home = folder.newFolder("home").toPath();
        Path dir = leftUnfinished(home);
        WorkflowContextListener listener = new WorkflowContextListener(
                Map.of("PRINTLAB_HOME", home.toString())::get, job -> { });

        try (WorkRootLock other = WorkRootLock.tryAcquire(home.resolve("work"))) {
            server = new TomcatTestServer(folder.getRoot().toPath()).listener(listener).start();

            JobSummary saved = JobSummaryWriter.read(dir.resolve(JobSummaryWriter.FILE_NAME));
            assertThat(saved.state()).isEqualTo(JobState.PROCESSING);
            assertThat(dir.resolve("run.pdf")).exists();
        }
    }

    @Test
    public void stoppingTheAppReleasesTheWorkFolder() throws Exception {
        Path home = folder.newFolder("home").toPath();
        WorkflowContextListener listener = new WorkflowContextListener(
                Map.of("PRINTLAB_HOME", home.toString())::get, job -> { });
        server = new TomcatTestServer(folder.getRoot().toPath()).listener(listener).start();
        assertThat(WorkRootLock.tryAcquire(home.resolve("work"))).isNull();

        server.close();
        server = null;

        try (WorkRootLock lock = WorkRootLock.tryAcquire(home.resolve("work"))) {
            assertThat(lock).isNotNull();
        }
    }

    /** A job.json in {@code home/work/j1} as a killed app left it, with its input. */
    private static Path leftUnfinished(Path home) throws IOException {
        Path dir = Files.createDirectories(home.resolve("work").resolve("j1"));
        Path input = Files.writeString(dir.resolve("run.pdf"), "x");
        Job job = Job.restore("j1", input, dir, Map.of("inputFileName", "run.pdf"), List.of(),
                List.of(),
                JobState.PROCESSING, Phase.PREPARE, "split", null);
        new JobSummaryWriter().write(job);
        return dir;
    }

    /** Writes a devices file with one device on {@code hotfolder/}, and its workflow. */
    private static void writeDevices(Path home, String glob) throws IOException {
        Files.createDirectories(home.resolve("config"));
        Files.createDirectories(home.resolve("workflows"));
        Files.createDirectories(home.resolve("hotfolder"));
        Files.writeString(home.resolve("config").resolve("input-devices.yaml"), """
                devices:
                  - name: statements
                    folder: hotfolder
                    glob: "%s"
                    workflow: workflows/ok.yaml
                """.formatted(glob));
        Files.writeString(home.resolve("workflows").resolve("ok.yaml"), """
                name: ok
                description: Sets the job properties and nothing else
                phases:
                  receive:
                    - name: set-job-props
                      type: SetJobPropsFromTextFile
                """);
    }

    /** The watcher threads the devices started, which are alive until the devices stop. */
    private static List<Thread> inputDeviceThreads() {
        List<Thread> threads = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().startsWith("input-device-") && t.isAlive()) {
                threads.add(t);
            }
        }
        return threads;
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(server.uri(path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(server.uri(path))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
