package dev.yjimmy.printlab.web;

import com.fasterxml.jackson.databind.JsonNode;
import dev.yjimmy.printlab.store.DocumentSelection;
import dev.yjimmy.printlab.store.DocumentPage;
import dev.yjimmy.printlab.store.DocumentSearch;
import dev.yjimmy.printlab.store.JdbcJobStore;
import dev.yjimmy.printlab.store.StoredDocument;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/**
 * The documents endpoints (PRD-14):
 * <ul>
 *   <li>{@code GET /api/documents?property=&value=&queue=&limit=&offset=}: a search across jobs,
 *       newest job first, with {@code X-Total-Count}. Needs {@code property} (with its
 *       {@code value}) or {@code queue}.</li>
 *   <li>{@code GET /api/documents/{id}/file}: the document's PDF or AFP file</li>
 *   <li>{@code GET /api/documents/{id}/structure}: the file's structure as JSON; at most
 *       {@value #MAX_STRUCTURE_PARSES} are parsed at once, and a request beyond that gets a 503
 *       with {@code Retry-After}</li>
 * </ul>
 */
@WebServlet(name = "documents", urlPatterns = "/api/documents/*")
public class DocumentsServlet extends JsonServlet {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 500;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[\\x21-\\x7e]{1,255}");

    /** Reads a file's structure for the response body: {@link DocumentStructure} in the app. */
    @FunctionalInterface
    interface StructureReader {
        Object read(String format, Path file) throws IOException, InterruptedException;
    }

    /**
     * How many structure requests are parsed at once. A parse runs on the request thread, and a
     * hostile content stream can make one slow, so requests beyond this get a 503 at once rather
     * than each holding one of Tomcat's worker threads.
     */
    static final int MAX_STRUCTURE_PARSES = 2;
    /** Seconds a turned-away structure request is told to wait ({@code Retry-After}). */
    static final int STRUCTURE_RETRY_AFTER_SECONDS = 5;

    private final StructureReader structureReader;
    private final Semaphore structureParses;

    public DocumentsServlet() {
        this(MAX_STRUCTURE_PARSES, DocumentsServlet::readStructure);
    }

    /** For tests: {@code maxParses} at once, read by {@code structureReader}. */
    DocumentsServlet(int maxParses, StructureReader structureReader) {
        this.structureReader = structureReader;
        this.structureParses = new Semaphore(maxParses);
    }

    private static Object readStructure(String format, Path file) throws IOException {
        return switch (format) {
            case "afp" -> DocumentStructure.afp(file);
            case "pdf" -> DocumentStructure.pdf(file);
            default -> throw new ApiException(422,
                    "there is no structure for a document of format '" + format + "'");
        };
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        JdbcJobStore jobs = ApiDatabase.require(getServletContext());
        String[] parts = segments(req.getPathInfo());
        if (parts.length == 0) {
            search(req, resp, jobs);
        } else if (parts.length == 2 && parts[1].equals("file")) {
            file(resp, jobs, outputRoot(), documentId(parts[0]));
        } else if (parts.length == 2 && parts[1].equals("structure")) {
            structure(resp, jobs, outputRoot(), documentId(parts[0]));
        } else {
            throw ApiException.notFound("there is no API resource at " + req.getPathInfo());
        }
    }

    /**
     * {@code POST /api/documents/reprint} with the JSON body {@code {"documentIds": [...]}}: a new
     * child job with just those documents, answered 201 with its id (PRD-15). With an
     * {@code Idempotency-Key} header, a repeat of the request gets the same child (PRD-17).
     */
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        ApiDatabase.require(getServletContext());
        String[] parts = segments(req.getPathInfo());
        if (parts.length != 1 || !parts[0].equals("reprint")) {
            throw ApiException.notFound("there is no API resource at " + req.getPathInfo());
        }
        ReprintService reprints = ApiServices.of(getServletContext()).reprints();
        if (reprints == null) {
            throw new ApiException(503, "reprinting needs the input devices running and a"
                    + " workflows/reprint.yaml");
        }
        ReprintService.Accepted accepted =
                reprints.reprint(documentIds(req), idempotencyKey(req));
        writeJson(resp, 201, Map.of("jobId", accepted.jobId(),
                "parentJobId", accepted.parentJobId(), "documents", accepted.documents()));
    }

    /** The {@code Idempotency-Key} header, or {@code null} if the request has none. */
    private static String idempotencyKey(HttpServletRequest req) {
        String key = req.getHeader("Idempotency-Key");
        if (key != null && !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw ApiException.badRequest(
                    "an Idempotency-Key is 1 to 255 printable ASCII characters without spaces");
        }
        return key;
    }

    /** The {@code documentIds} array in the request's JSON body. */
    private static List<Long> documentIds(HttpServletRequest req) throws IOException {
        JsonNode body;
        try {
            body = ApiJson.MAPPER.readTree(req.getInputStream());
        } catch (IOException e) {
            throw ApiException.badRequest("the body must be JSON like {\"documentIds\": [1, 2]}");
        }
        JsonNode ids = body == null ? null : body.get("documentIds");
        if (ids == null || !ids.isArray()) {
            throw ApiException.badRequest("the body must be JSON like {\"documentIds\": [1, 2]}");
        }
        List<Long> result = new ArrayList<>();
        for (JsonNode id : ids) {
            if (!id.isIntegralNumber() || !id.canConvertToLong()) {
                throw ApiException.badRequest("a document id is a whole number, not " + id);
            }
            result.add(id.asLong());
        }
        return result;
    }

    private void search(HttpServletRequest req, HttpServletResponse resp, JdbcJobStore jobs)
            throws IOException {
        String property = Params.text(req, "property");
        String value = req.getParameter("value");
        String queue = Params.text(req, "queue");
        if (property == null && queue == null) {
            throw ApiException.badRequest("search by property (with value) or by queue");
        }
        if (property != null && value == null) {
            throw ApiException.badRequest("property needs a value to match");
        }
        if (property == null && value != null) {
            throw ApiException.badRequest("value needs a property to match");
        }
        int limit = Params.integer(req, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT);
        int offset = Params.integer(req, "offset", 0, 0, Integer.MAX_VALUE);

        DocumentPage page = jobs.searchDocumentPage(
                new DocumentSearch(property, value, queue), limit, offset);
        resp.setHeader("X-Total-Count", String.valueOf(page.total()));
        writeJson(resp, 200, page.documents().stream().map(DocumentResponse::of).toList());
    }

    private static void file(HttpServletResponse resp, JdbcJobStore jobs, Path outputRoot,
            long id) throws IOException {
        Path file = locate(jobs, outputRoot, id);
        resp.setStatus(200);
        String type = contentType(file);
        resp.setContentType(type);
        resp.setContentLengthLong(Files.size(file));
        resp.setHeader("Content-Disposition", contentDisposition(id, type));
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(file, out);
        }
    }

    private void structure(HttpServletResponse resp, JdbcJobStore jobs, Path outputRoot,
            long id) throws IOException {
        StoredDocument doc = document(jobs, id);
        Path file = locate(jobs, outputRoot, id);
        String format = doc.document().property("format");
        if (format == null) {
            format = contentType(file).equals("application/pdf") ? "pdf"
                    : contentType(file).equals("application/afp") ? "afp" : "";
        }
        if (!structureParses.tryAcquire()) {
            resp.setHeader("Retry-After", String.valueOf(STRUCTURE_RETRY_AFTER_SECONDS));
            throw new ApiException(503, "the server is already reading as many document"
                    + " structures as it reads at once; try again in a few seconds");
        }
        Object body;
        try {
            body = structureReader.read(format, file);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "the server is stopping");
        } finally {
            structureParses.release();
        }
        writeJson(resp, 200, body);
    }

    /** The document with this id, or a 404. */
    private static StoredDocument document(JdbcJobStore jobs, long id) throws IOException {
        return jobs.findDocument(id)
                .orElseThrow(() -> ApiException.notFound("there is no document with id " + id));
    }

    /** The document's file in the output folder, or a 404 if it isn't there. */
    private static Path locate(JdbcJobStore jobs, Path outputRoot, long id) throws IOException {
        DocumentSelection selection = jobs.selectDocuments(List.of(id));
        if (selection.documents().isEmpty()) {
            throw ApiException.notFound("there is no document with id " + id);
        }
        StoredDocument doc = selection.documents().get(0);
        Optional<Path> file = OutputFiles.locate(outputRoot, doc,
                selection.byJob().get(doc.jobId()));
        return file.orElseThrow(() -> ApiException.notFound(
                "document " + id + " has no file in the output folder"));
    }

    private static long documentId(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("a document id is a number, not '" + text + "'");
        }
    }

    /**
     * A PDF opens in the browser; anything else (AFP, which no browser shows) downloads. Either
     * way the name is {@code document-<id>.<ext>}, built only from the id and a fixed extension,
     * so nothing from the file or the database reaches the header. Without it, a browser names
     * the download after the URL's last segment: {@code file}.
     */
    static String contentDisposition(long id, String contentType) {
        return switch (contentType) {
            case "application/pdf" -> "inline; filename=\"document-" + id + ".pdf\"";
            case "application/afp" -> "attachment; filename=\"document-" + id + ".afp\"";
            default -> "attachment; filename=\"document-" + id + "\"";
        };
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (name.endsWith(".afp")) {
            return "application/afp";
        }
        return "application/octet-stream";
    }

    private Path outputRoot() {
        return ApiServices.of(getServletContext()).outputRoot();
    }
}
