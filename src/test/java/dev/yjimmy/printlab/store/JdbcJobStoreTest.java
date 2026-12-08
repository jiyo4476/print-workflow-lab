package dev.yjimmy.printlab.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import dev.yjimmy.printlab.testsupport.TestDatabases;
import dev.yjimmy.printlab.testsupport.TestWorkflows;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.StepRegistry;
import dev.yjimmy.printlab.workflow.WorkflowEngine;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.logging.Logger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class JdbcJobStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Database db;
    private JdbcJobStore store;
    private Job job;

    @Before
    public void setUp() throws Exception {
        db = TestDatabases.fresh();
        store = new JdbcJobStore(db, TickingClock.oneSecondTicks());
        Path tmp = folder.getRoot().toPath();
        job = TestJobs.newJob(tmp, Files.writeString(tmp.resolve("in.pdf"), "x"));
        job.documents().add(new Document(1, tmp.resolve("1.afp"),
                Map.of("accountNumber", "111", "queue", "statements"), 1));
    }

    private int documentRows() throws Exception {
        try (Connection c = db.connect();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM documents")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    public void documentsChangedInPlaceAreSavedWhileTheJobRuns() throws Exception {
        store.save(job);
        job.documents().get(0).properties().put("queue", "exceptions");
        store.save(job);

        assertThat(store.findDocuments(job.id()).get(0).properties()).containsEntry("queue", "exceptions");
    }

    @Test
    public void reprintKeyIsStoredWithItsJobAndGoesWhenTheJobDoes() throws Exception {
        store.saveReprint(job, "key-1", "hash-1");

        assertThat(store.findReprintKey("key-1")).contains(new ReprintKey(job.id(), "hash-1"));
        assertThat(store.findReprintKey("key-2")).isEmpty();

        store.deleteJob(job.id());

        assertThat(store.findReprintKey("key-1")).isEmpty();
    }

    @Test
    public void aConflictingReprintKeyRollsBackTheChildAndItsDocuments() throws Exception {
        store.saveReprint(job, "key-1", "hash-1");
        Job child = new Job("other-job", job.inputFile(), job.workDir());
        child.documents().add(job.documents().getFirst());

        assertThrows(IOException.class, () -> store.saveReprint(child, "key-1", "hash-2"));

        assertThat(store.findJob(child.id())).isEmpty();
        assertThat(store.findDocuments(child.id())).isEmpty();
        assertThat(documentRows()).isEqualTo(1);
        assertThat(store.findReprintKey("key-1")).contains(new ReprintKey(job.id(), "hash-1"));

        store.saveReprint(child, "key-2", "hash-2");

        assertThat(store.findDocuments(child.id())).hasSize(1);
        assertThat(store.findReprintKey("key-2")).contains(new ReprintKey(child.id(), "hash-2"));
    }

    @Test
    public void changedDocumentsAreRewritten() throws Exception {
        store.save(job);
        job.documents().add(new Document(2, null, Map.of("accountNumber", "222"), 2));

        store.save(job);

        assertThat(store.findDocuments(job.id())).hasSize(2);
        assertThat(documentRows()).isEqualTo(2);
    }

    @Test
    public void unchangedDocumentsAreNotWrittenAgain() throws Exception {
        store.save(job);
        // Remove the rows behind the store's back. A save with unchanged documents doesn't
        // rewrite them, so they stay gone; this is what skipping the rewrite means.
        try (Connection c = db.connect();
                Statement s = c.createStatement()) {
            s.execute("DELETE FROM documents");
        }

        job.properties().put("pageCount", "3");
        store.save(job);

        assertThat(documentRows()).isZero();
        assertThat(store.findJob(job.id()).orElseThrow().summary().properties())
                .containsEntry("pageCount", "3");
    }

    @Test
    public void valuesTooLongForTheirColumnsAreCutRatherThanFailingTheSave() throws Exception {
        String longName = "n".repeat(300);
        String longValue = "v".repeat(5000);
        job.properties().put("note", longValue);
        job.properties().put(longName + "a", "first");
        job.properties().put(longName + "b", "second");
        job.properties().put("nul", "a\0b");
        job.documents().get(0).properties().put("note", longValue);
        job.documents().get(0).properties().put("queue", longValue);

        store.save(job);

        Map<String, String> saved = store.findJob(job.id()).orElseThrow().summary().properties();
        assertThat(saved.get("note")).hasSize(2000).endsWith("...");
        assertThat(saved).containsEntry("nul", "ab").containsValue("first");
        assertThat(store.findDocuments(job.id()).get(0).property("note")).hasSize(2000);
    }

    @Test
    public void cutValueDoesNotSplitASurrogatePair() throws Exception {
        // The 2000-character cut would fall between the two halves of the emoji.
        job.properties().put("note", "x".repeat(1996) + "😀" + "more");

        store.save(job);

        assertEquals("cut before the whole emoji", "x".repeat(1996) + "...",
                store.findJob(job.id()).orElseThrow().summary().properties().get("note"));
    }

    @Test
    public void anErrorMessageTooLongForItsColumnStillSavesTheFailure() throws Exception {
        store.save(job);
        WorkflowEngine engine = new WorkflowEngine(TestWorkflows.of(
                TestWorkflows.step("boom", "Boom")), boom("x".repeat(5000)),
                folder.getRoot().toPath().resolve("error"), TickingClock.oneSecondTicks(), store);

        engine.run(job);

        var saved = store.findJob(job.id()).orElseThrow().summary();
        assertThat(saved.state()).isEqualTo(JobState.ERROR);
        assertThat(saved.errorMessage()).hasSize(4000).endsWith("...");
    }

    private static StepRegistry boom(String message) {
        StepRegistry registry = new StepRegistry();
        registry.register("Boom", params -> j -> {
            throw new IllegalStateException(message);
        });
        return registry;
    }

    @Test
    public void selectedDocumentsComeWithTheirJobsDocuments() throws Exception {
        job.documents().add(new Document(2, null, Map.of("accountNumber", "222"), 2));
        store.save(job);
        long second = store.findStoredDocuments(job.id()).get(1).id();

        DocumentSelection selection = store.selectDocuments(List.of(second, second + 1000));

        assertThat(selection.documents()).extracting(StoredDocument::id).containsExactly(second);
        assertThat(selection.byJob().get(job.id())).hasSize(2)
                .extracting(StoredDocument::id).contains(second);
    }

    @Test
    public void failedJobsUnchangedDocumentsAreNotWrittenAgain() throws Exception {
        store.save(job);
        List<Long> ids = ids();

        // A failed job is rolled back to what was last saved, so its final save has nothing new
        // to write. Writing it anyway would take seconds for a large job, during a shutdown.
        new WorkflowEngine(TestWorkflows.of(TestWorkflows.step("boom", "Boom")), boom("boom"),
                folder.getRoot().toPath().resolve("error"), TickingClock.oneSecondTicks(), store)
                .run(job);

        assertThat(job.state()).isEqualTo(JobState.ERROR);
        assertThat(store.findJob(job.id()).orElseThrow().summary().state())
                .isEqualTo(JobState.ERROR);
        assertThat(ids()).isEqualTo(ids);
    }

    @Test
    public void documentsChangedSinceTheLastSaveAreWrittenWhenTheJobFails() throws Exception {
        store.save(job);
        job.documents().get(0).properties().put("queue", "exceptions");

        // Abandoning fails the job as it is now, which isn't what was last saved.
        new WorkflowEngine(TestWorkflows.of(TestWorkflows.step("boom", "Boom")), boom("boom"),
                folder.getRoot().toPath().resolve("error"), TickingClock.oneSecondTicks(), store)
                .abandon(job, "boom", "stopped");

        assertThat(store.findDocuments(job.id()).get(0).properties())
                .containsEntry("queue", "exceptions");
    }

    private List<Long> ids() throws Exception {
        return store.findStoredDocuments(job.id()).stream().map(StoredDocument::id).toList();
    }

    @Test
    public void finishedJobsAreSavedInFull() throws Exception {
        store.save(job);
        try (Connection c = db.connect();
                Statement s = c.createStatement()) {
            s.execute("DELETE FROM documents");
        }

        // The engine finishes the job, and its final save writes the documents again even though
        // they haven't changed since the last save.
        new WorkflowEngine(TestWorkflows.of(), new StepRegistry(), folder.getRoot().toPath(),
                TickingClock.oneSecondTicks(), store).run(job);

        assertThat(job.state()).isEqualTo(JobState.COMPLETE);
        assertThat(documentRows()).isEqualTo(1);
    }

    @Test
    public void selectionIsOneSnapshotWhenASaveRewritesTheJobBetweenReads() throws Exception {
        // Always H2: the save is run between the selection's reads by wrapping its connections.
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        Database.open(url, "sa", "");
        InterleavingDriver driver = new InterleavingDriver();
        DriverManager.registerDriver(driver);
        try {
            Constructor<Database> wrapped = Database.class.getDeclaredConstructor(
                    String.class, String.class, String.class);
            wrapped.setAccessible(true);
            JdbcJobStore store = new JdbcJobStore(
                    wrapped.newInstance(InterleavingDriver.PREFIX + url, "sa", ""),
                    TickingClock.oneSecondTicks());
            job.documents().add(new Document(2, null, Map.of("accountNumber", "222"), 2));
            store.save(job);
            long first = store.findStoredDocuments(job.id()).get(0).id();
            // Rewriting the documents gives them new ids.
            driver.beforeSecondQuery(() -> {
                job.documents().add(new Document(3, null, Map.of("accountNumber", "333"), 3));
                store.save(job);
            });

            DocumentSelection selection = store.selectDocuments(List.of(first));

            assertThat(driver.ran()).as("the save ran between the reads").isTrue();
            assertThat(store.findStoredDocuments(job.id())).as("after the save").hasSize(3)
                    .extracting(StoredDocument::id).doesNotContain(first);
            assertThat(selection.byJob().get(job.id())).as("siblings read with the selection")
                    .hasSize(2).extracting(StoredDocument::id).contains(first);
        } finally {
            DriverManager.deregisterDriver(driver);
        }
    }

    /**
     * Opens {@code jdbc:interleave:<url>} as {@code <url>}, and runs a task once, just before the
     * second statement on one connection: the first connection to get that far after
     * {@link #beforeSecondQuery} is called.
     */
    private static final class InterleavingDriver implements Driver {
        static final String PREFIX = "jdbc:interleave:";
        private final AtomicReference<ThrowingTask> task = new AtomicReference<>();
        private final AtomicBoolean ran = new AtomicBoolean();

        @FunctionalInterface
        interface ThrowingTask {
            void run() throws Exception;
        }

        void beforeSecondQuery(ThrowingTask next) {
            task.set(next);
        }

        boolean ran() {
            return ran.get();
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            Connection c = DriverManager.getConnection(url.substring(PREFIX.length()), info);
            AtomicInteger executions = new AtomicInteger();
            // Statements are wrapped as the interface their method returns (PreparedStatement...).
            return (Connection) proxy(Connection.class, c, name -> { }, (method, result) ->
                    result instanceof Statement ? proxy(method.getReturnType(), result, name -> {
                        if (name.startsWith("execute") && executions.incrementAndGet() == 2) {
                            ThrowingTask next = task.getAndSet(null);
                            if (next != null) {
                                next.run();
                                ran.set(true);
                            }
                        }
                    }, (m, r) -> r) : result);
        }

        @FunctionalInterface
        private interface Before {
            void call(String methodName) throws Exception;
        }

        /** {@code target} as {@code type}, calling {@code before} first and mapping each result. */
        private static Object proxy(Class<?> type, Object target, Before before,
                BiFunction<Method, Object, Object> after) {
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (self, method, args) -> {
                        before.call(method.getName());
                        try {
                            return after.apply(method, method.invoke(target, args));
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        @Override
        public boolean acceptsURL(String url) {
            return url.startsWith(PREFIX);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }
}
