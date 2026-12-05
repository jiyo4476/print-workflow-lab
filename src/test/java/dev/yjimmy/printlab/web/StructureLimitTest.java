package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/**
 * {@code GET /api/documents/{id}/structure} parses the file on the request thread, and a hostile
 * content stream can make that slow. Only so many parses run at once; the rest are turned away
 * at once instead of each holding a Tomcat thread.
 */
public class StructureLimitTest extends ApiTestBase {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    /** One parse at a time, and the first one waits until the test lets it go. */
    @Override
    protected DocumentsServlet documentsServlet() {
        return new DocumentsServlet(1, (format, file) -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never released the parse");
            }
            return Map.of("format", format);
        });
    }

    @Test(timeout = 30_000)
    public void structureRequestsBeyondTheLimitAreTurnedAwayAt503() throws Exception {
        completedJob("job-a", document("job-a", 1, "statements", "111"));
        Path pdf = output.resolve("job-a").resolve("statements").resolve("00001.pdf");
        Files.createDirectories(pdf.getParent());
        Files.writeString(pdf, "%PDF-1.4");
        long id = ApiJson.MAPPER.readTree(get("/api/jobs/job-a/documents").body())
                .get(0).get("id").asLong();
        String path = "/api/documents/" + id + "/structure";

        CompletableFuture<HttpResponse<String>> first = HttpClient.newHttpClient().sendAsync(
                HttpRequest.newBuilder(server.uri(path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue("the first parse started", entered.await(10, TimeUnit.SECONDS));

        HttpResponse<String> second = get(path);

        assertEquals("while the first is parsing", 503, second.statusCode());
        assertThat(second.headers().firstValue("Retry-After")).isPresent();
        JsonNode error = ApiJson.MAPPER.readTree(second.body());
        assertEquals("JSON status", 503, error.get("status").asInt());
        release.countDown();
        assertEquals("the first finishes", 200, first.get(10, TimeUnit.SECONDS).statusCode());
        assertEquals("the permit is back", 200, get(path).statusCode());
    }
}
