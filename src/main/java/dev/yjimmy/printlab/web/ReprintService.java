package dev.yjimmy.printlab.web;

import dev.yjimmy.printlab.steps.MarkReprintStep;
import dev.yjimmy.printlab.store.DocumentSelection;
import dev.yjimmy.printlab.store.JdbcJobStore;
import dev.yjimmy.printlab.store.ReprintKey;
import dev.yjimmy.printlab.store.StoredDocument;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reprints selected documents as a new child job (PRD-15, FR-1 to FR-4). The child gets copies of
 * the documents' output files and their properties, and records its parent job. It is queued on
 * the job thread to run through the {@code reprint} workflow.
 *
 * <p>Nothing is created unless every document is found and all of them come from one job
 * (Q-06), so a bad request leaves no partial reprint behind.
 *
 * <p>A request may carry an Idempotency-Key (PRD-17). The key is stored with the child job, so a
 * repeat of the request, even after a restart, answers with that child instead of making another.
 */
final class ReprintService {

    private static final Logger log = LoggerFactory.getLogger(ReprintService.class);

    /** A reprint that was queued. */
    record Accepted(String jobId, String parentJobId, int documents) {}

    /** The job property a child job records its parent under. */
    static final String PARENT_PROPERTY = "parentJobId";
    /** The request file a child job takes as its input, which records what was asked for. */
    static final String REQUEST_FILE = "reprint.request";

    private final JdbcJobStore jobs;
    private final JobQueue queue;
    private final Path workRoot;
    private final Path outputRoot;

    ReprintService(JdbcJobStore jobs, JobQueue queue, Path workRoot, Path outputRoot) {
        this.jobs = jobs;
        this.queue = queue;
        this.workRoot = workRoot;
        this.outputRoot = outputRoot;
    }

    /**
     * Creates and queues the child job. Synchronized, so two requests with one key can't both
     * find it unused.
     *
     * @param key the request's Idempotency-Key, or {@code null} if it has none
     * @throws ApiException 400 if no documents are named, or they come from more than one job;
     *     404 if one of them doesn't exist; 409 if one has no file in the output folder, or the
     *     key was used for different documents
     */
    synchronized Accepted reprint(List<Long> requested, String key) throws IOException {
        Set<Long> ids = new LinkedHashSet<>(requested);
        if (ids.isEmpty()) {
            throw ApiException.badRequest("list the ids of the documents to reprint");
        }
        String asked = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        String hash = sha256(asked);
        if (key != null) {
            Optional<ReprintKey> used = jobs.findReprintKey(key);
            if (used.isPresent()) {
                return repeat(used.get(), hash, ids.size());
            }
        }
        // One snapshot for all the documents and their siblings: see selectDocuments.
        DocumentSelection selection = jobs.selectDocuments(List.copyOf(ids));
        List<StoredDocument> docs = selection.documents();
        Set<Long> found = docs.stream().map(StoredDocument::id).collect(Collectors.toSet());
        for (long id : ids) {
            if (!found.contains(id)) {
                throw ApiException.notFound("there is no document with id " + id);
            }
        }
        Set<String> sources = docs.stream().map(StoredDocument::jobId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (sources.size() > 1) {
            throw ApiException.badRequest("a reprint takes documents from one job, but these come"
                    + " from jobs " + String.join(", ", sources) + "; reprint each job's"
                    + " documents separately");
        }
        String parent = sources.iterator().next();

        List<StoredDocument> parentDocs = selection.byJob().get(parent);
        List<Path> files = new ArrayList<>();
        for (StoredDocument doc : docs) {
            Optional<Path> file = OutputFiles.locate(outputRoot, doc, parentDocs);
            files.add(file.orElseThrow(() -> new ApiException(409, "document " + doc.id()
                    + " has no file in the output folder, so it can't be reprinted")));
        }

        String childId = Job.newId();
        Path workDir = workRoot.resolve(childId);
        Files.createDirectories(workDir);
        boolean queued = false;
        try {
            submit(childId, workDir, parent, asked, docs, files, key, hash);
            queued = true;
        } finally {
            if (!queued) {
                // It holds copies of customer documents and no job will ever use them.
                delete(workDir);
            }
        }
        return new Accepted(childId, parent, docs.size());
    }

    /** Writes the child job into {@code workDir}, saves it and queues it. */
    private void submit(String childId, Path workDir, String parent, String asked,
            List<StoredDocument> docs, List<Path> files, String key, String hash) throws IOException {
        Path request = workDir.resolve(REQUEST_FILE);
        Files.writeString(request, "parentJobId=" + parent + System.lineSeparator()
                + "documentIds=" + asked + System.lineSeparator());
        Job job = new Job(childId, request, workDir);
        job.properties().put(PARENT_PROPERTY, parent);
        for (int i = 0; i < docs.size(); i++) {
            int sequence = i + 1;
            Path source = files.get(i);
            Path copy = workDir.resolve(String.format("%05d", sequence) + extension(source));
            Files.copy(source, copy);
            Document original = docs.get(i).document();
            job.documents().add(new Document(sequence, copy, childProperties(original), sequence));
        }
        if (key == null) {
            jobs.save(job);
        } else {
            jobs.saveReprint(job, key, hash);
        }
        try {
            queue.submit(job, () -> { });
        } catch (IllegalStateException e) {
            // A job that never reached the queue must not stay in the database as received.
            jobs.deleteJob(childId);
            throw new ApiException(503, e.getMessage());
        }
    }

    /**
     * The original's properties, without {@link MarkReprintStep#MARKED}. The child's pages are
     * not marked yet, whatever the original says: the property may have come from the file (a
     * TLE of that name), and it would make MarkReprint skip the document, so the reprint would
     * go out looking like the original. Reprinting a reprint marks it again, which is the safe
     * way round.
     */
    private static Map<String, String> childProperties(Document original) {
        Map<String, String> properties = new LinkedHashMap<>(original.properties());
        properties.remove(MarkReprintStep.MARKED);
        return properties;
    }

    /** The folder and its files; a reprint's work folder has no subfolders before it runs. */
    private static void delete(Path dir) {
        try {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
                for (Path file : files) {
                    Files.delete(file);
                }
            }
            Files.delete(dir);
        } catch (IOException e) {
            log.warn("Could not remove {}: {}", dir, e.toString());
        }
    }

    /** The answer already given for a key, if the request is the one it was given for. */
    private Accepted repeat(ReprintKey used, String hash, int documents) throws IOException {
        if (!used.requestHash().equals(hash)) {
            throw new ApiException(409, "this Idempotency-Key was already used to reprint"
                    + " different documents");
        }
        String parent = jobs.findJob(used.jobId())
                .orElseThrow(() -> ApiException.notFound(
                        "there is no job with id " + used.jobId()))
                .summary().properties().get(PARENT_PROPERTY);
        return new Accepted(used.jobId(), parent, documents);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime has SHA-256", e);
        }
    }

    /** The file's extension with its dot, or an empty string if it has none. */
    private static String extension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot);
    }
}
