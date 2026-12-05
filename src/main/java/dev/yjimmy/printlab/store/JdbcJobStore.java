package dev.yjimmy.printlab.store;

import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobStore;
import dev.yjimmy.printlab.workflow.JobSummary;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps jobs and their documents in the database (PRD-13). {@link #save} writes a job's row,
 * properties, steps and documents in one transaction, so a failure part way leaves nothing
 * behind. The read methods are for the API (PRD-14) and the reprint and retry actions.
 */
public final class JdbcJobStore implements JobStore {

    private final Database db;
    private final Clock clock;
    private final JobRepository jobs = new JobRepository();
    private final DocumentRepository documents = new DocumentRepository();
    /**
     * The documents each unfinished job last saved. A job's documents rarely change between
     * steps, so an unchanged list is not written again, which also keeps the documents' ids.
     * Entries are dropped once the job is complete or failed, so the map only holds the jobs in
     * progress.
     */
    private final Map<String, List<Document>> savedDocuments = new ConcurrentHashMap<>();

    /** @param clock gives the time a job is first saved, which orders the job lists */
    public JdbcJobStore(Database db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Override
    public void save(Job job) throws IOException {
        save(job, c -> { });
    }

    /**
     * Saves a new reprint job and the Idempotency-Key it was asked with, in one transaction, so
     * neither is ever there without the other.
     */
    public void saveReprint(Job job, String key, String requestHash) throws IOException {
        save(job, c -> jobs.insertReprintKey(c, key, requestHash, job.id()));
    }

    /** What was recorded under an Idempotency-Key, or empty if no reprint has used it. */
    public Optional<ReprintKey> findReprintKey(String key) throws IOException {
        return read(c -> jobs.findReprintKey(c, key));
    }

    /** More writes that belong in a save's transaction, after the job's own rows. */
    @FunctionalInterface
    private interface Write {
        void run(Connection c) throws SQLException;
    }

    private void save(Job job, Write also) throws IOException {
        try (Connection c = db.connect()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                jobs.upsert(c, JobSummary.of(job), clock.instant());
                jobs.replaceProperties(c, job.id(), job.properties());
                jobs.replaceSteps(c, job.id(), job.stepRecords());
                boolean finished = job.state() == JobState.COMPLETE || job.state() == JobState.ERROR;
                // A completed job's documents are always written in full, as a final record. A
                // failed job's are not: it was rolled back to what was last saved, and rewriting
                // thousands of documents can outlast the grace a shutdown gives it.
                if (job.state() == JobState.COMPLETE
                        || !job.documents().equals(savedDocuments.get(job.id()))) {
                    documents.replaceAll(c, job.id(), job.documents());
                }
                also.run(c);
                c.commit();
                if (finished) {
                    savedDocuments.remove(job.id());
                } else {
                    // Copies: a step may change a document's properties in place, which must
                    // still compare unequal at the next save.
                    savedDocuments.put(job.id(), job.documents().stream()
                            .map(d -> new Document(d.sequence(), d.file(), d.properties(), d.inputSequence()))
                            .toList());
                }
            } catch (SQLException | RuntimeException e) {
                rollback(c, e);
                throw e;
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IOException("could not save job " + job.id() + ": " + e.getMessage(), e);
        }
    }

    private static void rollback(Connection c, Exception cause) {
        try {
            c.rollback();
        } catch (SQLException rollbackFailure) {
            cause.addSuppressed(rollbackFailure);
        }
    }

    /** The job, or empty if the database has no job with that id. */
    public Optional<StoredJob> findJob(String jobId) throws IOException {
        return read(c -> jobs.find(c, jobId));
    }

    /** One page of jobs, newest first. {@code offset} counts from the newest job. */
    public List<StoredJob> listNewestFirst(int limit, int offset) throws IOException {
        return read(c -> jobs.listNewestFirst(c, limit, offset));
    }

    /** One page of the jobs in {@code state}, newest first. */
    public List<StoredJob> listByState(JobState state, int limit, int offset) throws IOException {
        return read(c -> jobs.listByState(c, state, limit, offset));
    }

    /** The job's documents in sequence order. */
    public List<Document> findDocuments(String jobId) throws IOException {
        return read(c -> documents.findByJob(c, jobId));
    }

    /** Every document whose property {@code name} has exactly {@code value}, in any job. */
    public List<StoredDocument> findDocumentsByProperty(String name, String value)
            throws IOException {
        return read(c -> documents.findByPropertyValue(c, name, value));
    }

    /** Every document in {@code queue}, in any job. */
    public List<StoredDocument> findDocumentsByQueue(String queue) throws IOException {
        return read(c -> documents.findByQueue(c, queue));
    }

    /** The document with this id, or empty if there's none. */
    public Optional<StoredDocument> findDocument(long id) throws IOException {
        return read(c -> documents.find(c, id));
    }

    /** All of a job's documents with their ids, in sequence order. */
    public List<StoredDocument> findStoredDocuments(String jobId) throws IOException {
        return read(c -> documents.findStoredByJob(c, jobId));
    }

    /**
     * The documents with these ids, and all the documents of their jobs, in one snapshot. A save
     * that rewrites a job's documents gives them new ids, so reading them apart could pair an id
     * from before a save with siblings from after it.
     */
    public DocumentSelection selectDocuments(List<Long> ids) throws IOException {
        return readSnapshot(c -> {
            List<StoredDocument> found = new ArrayList<>();
            Map<String, List<StoredDocument>> byJob = new HashMap<>();
            for (long id : ids) {
                Optional<StoredDocument> doc = documents.find(c, id);
                if (doc.isEmpty()) {
                    continue;
                }
                found.add(doc.get());
                String jobId = doc.get().jobId();
                if (!byJob.containsKey(jobId)) {
                    byJob.put(jobId, documents.findStoredByJob(c, jobId));
                }
            }
            return new DocumentSelection(found, byJob);
        });
    }

    /**
     * One page of the documents {@code filter} matches, newest job first, with the total. Both
     * are read in one snapshot, so a save between them can't make the total and the page disagree.
     */
    public DocumentPage searchDocumentPage(DocumentSearch filter, int limit, int offset)
            throws IOException {
        return readSnapshot(c -> new DocumentPage(documents.count(c, filter),
                documents.search(c, filter, limit, offset)));
    }

    /** One page of a job's documents in sequence order, optionally in one queue, with the total. */
    public DocumentPage documentPageOfJob(String jobId, String queue, int limit, int offset)
            throws IOException {
        return readSnapshot(c -> new DocumentPage(documents.countByJob(c, jobId, queue),
                documents.pageByJob(c, jobId, queue, limit, offset)));
    }

    /** Deletes a job and, with it, its steps, properties and documents. */
    public boolean deleteJob(String jobId) throws IOException {
        savedDocuments.remove(jobId);
        try (Connection c = db.connect()) {
            return jobs.delete(c, jobId);
        } catch (SQLException e) {
            throw new IOException("could not delete job " + jobId + ": " + e.getMessage(), e);
        }
    }

    /** A query's result. */
    @FunctionalInterface
    private interface Query<T> {
        T run(Connection c) throws SQLException;
    }

    private <T> T read(Query<T> query) throws IOException {
        try (Connection c = db.connect()) {
            return query.run(c);
        } catch (SQLException e) {
            throw new IOException("could not read from " + db.url() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Runs several reads in one transaction at repeatable-read isolation, so they all see the
     * same data. Under the default isolation each statement could see a different save.
     */
    private <T> T readSnapshot(Query<T> query) throws IOException {
        try (Connection c = db.connect()) {
            boolean autoCommit = c.getAutoCommit();
            int isolation = c.getTransactionIsolation();
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                T result = query.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                rollback(c, e);
                throw e;
            } finally {
                c.setTransactionIsolation(isolation);
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IOException("could not read from " + db.url() + ": " + e.getMessage(), e);
        }
    }
}
