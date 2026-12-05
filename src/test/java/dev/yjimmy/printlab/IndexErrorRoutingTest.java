package dev.yjimmy.printlab;

import static org.assertj.core.api.Assertions.assertThat;

import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TestWorkflows;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.workflow.StepRegistry;
import dev.yjimmy.printlab.workflow.WorkflowDefinition;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Every shipped workflow that routes documents sends one marked {@code indexError} (a missing or
 * too-long index value) to the exceptions queue, even when its address is otherwise good.
 */
public class IndexErrorRoutingTest {

    private static final List<String> WORKFLOWS = List.of("statements", "statements-preflight",
            "statements-afp", "statements-afp-legacy", "statements-dpart");

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void aDocumentWithAnIndexErrorGoesToExceptionsInEveryShippedWorkflow() throws Exception {
        for (String name : WORKFLOWS) {
            Path tmp = folder.newFolder(name).toPath();
            WorkflowDefinition definition = TestWorkflows.load(name, tmp.resolve("output"));
            WorkflowDefinition.StepDefinition route = definition.steps().stream()
                    .filter(s -> s.type().equals("RouteDocuments")).findFirst().orElseThrow();
            Path input = Files.writeString(tmp.resolve("in.pdf"), "x");
            Job job = TestJobs.newJob(tmp, input);
            job.documents().add(document(1, Map.of("zip", "80202", "name", "AVERY",
                    "accountNumber", "1111111111", "pageCount", "1",
                    "indexError", "too long: accountNumber (2100 characters)"), input));
            job.documents().add(document(2, Map.of("zip", "80202", "name", "AVERY",
                    "accountNumber", "2222222222", "pageCount", "1"), input));

            StepRegistry.withBuiltIns().create(route).execute(job);

            assertThat(job.documents().get(0).property("queue")).as(name).isEqualTo("exceptions");
            assertThat(job.documents().get(1).property("queue")).as(name).isNotEqualTo("exceptions");
        }
    }

    private static Document document(int sequence, Map<String, String> props, Path file) {
        return new Document(sequence, file, new HashMap<>(props), sequence);
    }
}
