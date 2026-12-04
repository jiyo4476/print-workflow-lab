package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.yjimmy.printlab.store.StoredJob;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TestWorkflows;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.WorkflowEngine;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.Phase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class WebEdgeTest extends ApiTestBase {

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder retry() {
        return HttpRequest.newBuilder(server.uri("/api/jobs/nope/retry"))
                .POST(HttpRequest.BodyPublishers.noBody());
    }

    @Test
    public void postsFromAnotherSiteAreRefused() throws Exception {
        // 404 means the request was let through to look for the job.
        assertThat(send(retry()).statusCode()).isEqualTo(404);
        assertThat(send(retry().header("Sec-Fetch-Site", "same-origin")).statusCode()).isEqualTo(404);
        URI uri = server.uri("/");
        assertThat(send(retry().header("Origin", "http://" + uri.getAuthority())).statusCode())
                .isEqualTo(404);
        assertThat(send(retry().header("Sec-Fetch-Site", "cross-site")).statusCode()).isEqualTo(403);
        assertThat(send(retry().header("Sec-Fetch-Site", "same-site")).statusCode()).isEqualTo(403);
        assertThat(send(retry().header("Origin", "http://evil.example")).statusCode()).isEqualTo(403);
        assertThat(send(retry().header("Origin", "null")).statusCode()).isEqualTo(403);
    }

    @Test
    public void anUnsupportedMethodAnswersInJson() throws Exception {
        var response = send(HttpRequest.newBuilder(server.uri("/api/jobs"))
                .PUT(HttpRequest.BodyPublishers.noBody()));
        assertThat(response.statusCode()).isEqualTo(405);
        assertThat(ApiJson.MAPPER.readTree(response.body()).get("status").asInt()).isEqualTo(405);
    }

    @Test
    public void anErrorFromAServletAnswersInJsonWithoutItsTrace() throws Exception {
        server.close();
        server = new TomcatTestServer(tmp).servlet("deep", new JsonServlet() {
            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
                throw new StackOverflowError("secret");
            }
        }, "/deep").start();
        var response = send(HttpRequest.newBuilder(server.uri("/deep")));
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("internal server error").doesNotContain("secret");
    }

    @Test
    public void aLimitPastTheLargestNumberIsCapped() throws Exception {
        assertThat(get("/api/jobs?limit=99999999999999999999").statusCode()).isEqualTo(200);
        assertThat(get("/api/jobs?limit=-99999999999999999999").statusCode()).isEqualTo(400);
    }

    @Test
    public void serverFoldersStayOutOfResponses() {
        JobResponse response = JobResponse.of(new StoredJob(new JobSummary("j", JobState.ERROR,
                Phase.PRINT, "s", "cannot read C:\\Users\\Jane Doe\\lab\\work\\a.pdf: denied",
                Map.of("outputDir", "C:\\lab\\output", "mailClass", "first"), 0, List.of()),
                Instant.EPOCH));
        assertThat(response.properties()).containsOnlyKeys("mailClass");
        assertThat(response.errorMessage()).isEqualTo("cannot read <path>: denied");
        assertThat(JobResponse.scrub("open /home/Jane Doe/lab/a.pdf failed"))
                .isEqualTo("open <path> failed");
        assertThat(JobResponse.scrub("copy \\\\server\\share\\a.pdf failed"))
                .isEqualTo("copy <path> failed");
    }

    @Test
    public void pdfNamesInAnErrorAreNotTakenForPaths() {
        for (String message : List.of(
                "object 5 0 R's /Filter and /DecodeParms must be direct objects",
                "the stream at offset 9 isn't a cross-reference stream (/Type /XRef)",
                "the PDF has no /DPartRoot; run SplitPdf or add /DParts",
                "/W [1 2 1] and /Index don't agree")) {
            assertThat(JobResponse.scrub(message)).isEqualTo(message);
        }
        assertThat(JobResponse.scrub("read /srv/lab/a.pdf: no /Root/Pages found"))
                .startsWith("read <path>: no ");
    }

    @Test
    public void aReprintThatFailsLeavesNoWorkFolder() throws Exception {
        writtenJob("job-f", 1);
        long id = store.findStoredDocuments("job-f").get(0).id();
        reprintQueue.refuse = true;
        List<String> before = folders();
        try {
            reprints.reprint(List.of(id), null);
            throw new AssertionError("expected a refusal");
        } catch (ApiException e) {
            assertThat(e.status()).isEqualTo(503);
        }
        assertThat(folders()).isEqualTo(before);
    }

    private void writtenJob(String id, int n) throws Exception {
        Job job = TestJobs.newJob(id, tmp, tmp.resolve(id + "-in.pdf"));
        for (int i = 1; i <= n; i++) {
            Path file = Files.writeString(tmp.resolve(id + "-" + i + ".pdf"), "doc");
            job.documents().add(new Document(i, file, Map.of("format", "pdf", "queue", "statements"), i));
        }
        new WorkflowEngine(TestWorkflows.of(TestWorkflows.step("write", "WriteOutput")), registry,
                tmp.resolve("error"), TickingClock.oneSecondTicks(), store).run(job);
        Files.createDirectories(tmp.resolve("work"));
    }

    private List<String> folders() throws Exception {
        try (var paths = Files.list(tmp.resolve("work"))) {
            return paths.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }
}
