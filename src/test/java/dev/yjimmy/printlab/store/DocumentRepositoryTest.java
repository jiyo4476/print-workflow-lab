package dev.yjimmy.printlab.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.TestDatabases;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.Phase;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.IntStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DocumentRepositoryTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Database db;
    private final JobRepository jobs = new JobRepository();
    private final DocumentRepository documents = new DocumentRepository();

    @Before
    public void setUp() throws Exception {
        db = TestDatabases.fresh();
    }

    private void addJob(Connection c, String id) throws Exception {
        jobs.upsert(c, new JobSummary(id, JobState.COMPLETE, Phase.COMPLETE, null, null,
                Map.of(), 0, List.of()), TickingClock.DEFAULT_START);
    }

    private static Document doc(int sequence, String account, String queue) {
        return new Document(sequence, Path.of("out", "doc" + sequence + ".afp"),
                Map.of("accountNumber", account, "queue", queue, "format", "afp"), sequence);
    }

    @Test
    public void insertWithPropertiesAndFindByJob() throws Exception {
        try (Connection c = db.connect()) {
            addJob(c, "j1");
            documents.replaceAll(c, "j1", List.of(
                    doc(1, "111", "statements"), doc(2, "222", "exceptions")));

            List<Document> found = documents.findByJob(c, "j1");
            assertThat(found).containsExactly(
                    doc(1, "111", "statements"), doc(2, "222", "exceptions"));
            assertThat(found.get(1).property("queue")).isEqualTo("exceptions");
        }
    }

    @Test
    public void propertiesComeBackInTheOrderTheyWereSaved() throws Exception {
        Map<String, String> props = new java.util.LinkedHashMap<>();
        props.put("zip", "80202");
        props.put("accountNumber", "111");
        props.put("name", "AVERY");
        props.put("format", "pdf");
        try (Connection c = db.connect()) {
            addJob(c, "j1");
            documents.replaceAll(c, "j1", List.of(new Document(1, Path.of("d1.pdf"), props, 1)));

            assertThat(documents.findByJob(c, "j1").get(0).properties().keySet())
                    .as("documents.csv columns follow this order, so a reload must keep it")
                    .containsExactly("zip", "accountNumber", "name", "format");
        }
    }

    @Test
    public void findByPropertyValue() throws Exception {
        try (Connection c = db.connect()) {
            addJob(c, "j1");
            addJob(c, "j2");
            documents.replaceAll(c, "j1", List.of(doc(1, "1234567890", "statements")));
            documents.replaceAll(c, "j2", List.of(
                    doc(1, "9999999999", "statements"), doc(2, "1234567890", "statements")));

            assertThat(documents.findByPropertyValue(c, "accountNumber", "1234567890"))
                    .extracting(StoredDocument::jobId).containsExactly("j1", "j2");
            assertThat(documents.findByPropertyValue(c, "accountNumber", "0000000000"))
                    .isEmpty();
        }
    }

    @Test
    public void findByQueue() throws Exception {
        try (Connection c = db.connect()) {
            addJob(c, "j1");
            documents.replaceAll(c, "j1", List.of(
                    doc(1, "111", "statements"), doc(2, "222", "exceptions")));

            assertThat(documents.findByQueue(c, "exceptions"))
                    .extracting(d -> d.document().sequence()).containsExactly(2);
        }
    }

    @Test
    public void deletingJobCascadesToDocumentsAndProperties() throws Exception {
        try (Connection c = db.connect()) {
            addJob(c, "j1");
            documents.replaceAll(c, "j1", List.of(doc(1, "111", "statements")));

            assertThat(jobs.delete(c, "j1")).isTrue();

            assertThat(documents.findByJob(c, "j1")).isEmpty();
            assertThat(documents.findByPropertyValue(c, "accountNumber", "111")).isEmpty();
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM document_properties")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    public void manyDocumentsAreWrittenInBatchesNotOneAtATime() throws Exception {
        List<Document> many = IntStream.rangeClosed(1, 2500)
                .mapToObj(i -> doc(i, "account" + i, "statements")).toList();
        AtomicInteger executions = new AtomicInteger();
        try (Connection c = db.connect()) {
            addJob(c, "j1");

            documents.replaceAll(countingExecutions(c, executions), "j1", many);

            // The delete, then a few batches: each one is a round trip to the database, so
            // their number must not grow with every document.
            assertThat(executions.get()).isLessThan(20);
        }
    }

    @Test
    public void everyDocumentKeepsItsOwnPropertiesAcrossBatches() throws Exception {
        // More than two batches, with documents that have no properties among them.
        List<Document> many = IntStream.rangeClosed(1, 2500)
                .mapToObj(i -> i % 7 == 0 ? new Document(i, null, Map.of(), i)
                        : doc(i, "account" + i, "statements"))
                .toList();
        try (Connection c = db.connect()) {
            addJob(c, "j1");

            documents.replaceAll(c, "j1", many);

            List<StoredDocument> found = documents.findStoredByJob(c, "j1");
            assertThat(found).extracting(StoredDocument::document).containsExactlyElementsOf(many);
            // Ids go up with the order the documents were given in.
            assertThat(found).extracting(StoredDocument::id).isSorted().doesNotHaveDuplicates();
        }
    }

    /** {@code c}, counting the statements executed on it: a batch counts once. */
    private static Connection countingExecutions(Connection c, AtomicInteger executions) {
        return proxy(Connection.class, c, (method, result) ->
                result instanceof PreparedStatement ps
                        ? proxy(PreparedStatement.class, ps, (m, r) -> {
                            if (m.getName().startsWith("execute")) {
                                executions.incrementAndGet();
                            }
                            return r;
                        })
                        : result);
    }

    private static <T> T proxy(Class<T> type, T target,
            BiFunction<Method, Object, Object> after) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (self, method, args) -> {
                    try {
                        return after.apply(method, method.invoke(target, args));
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }));
    }

    @Test
    public void saveIsTransactional() throws Exception {
        JdbcJobStore store = new JdbcJobStore(db, TickingClock.oneSecondTicks());
        Path tmp = folder.getRoot().toPath();
        Job job = TestJobs.newJob(tmp, Files.writeString(tmp.resolve("in.pdf"), "x"));
        // The job row and its properties are written first. The document's file path is longer
        // than its column allows (a path is never cut), so the save fails part way through.
        job.documents().add(new Document(1, Path.of("x".repeat(1100)),
                Map.of("accountNumber", "1"), 1));

        assertThatThrownBy(() -> store.save(job)).isInstanceOf(IOException.class);

        assertThat(store.findJob(job.id())).isEmpty();
        assertThat(store.findDocuments(job.id())).isEmpty();
    }
}
