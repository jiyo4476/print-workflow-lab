package dev.yjimmy.printlab.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.RecordingStep;
import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.testsupport.TickingClock;
import dev.yjimmy.printlab.workflow.WorkflowDefinition.StepDefinition;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class WorkflowChecksTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static WorkflowDefinition definition(String... names) {
        return new WorkflowDefinition("w", null, java.util.Arrays.stream(names)
                .map(name -> new StepDefinition(name, "T", Map.of())).toList());
    }

    private Path yaml(String text) throws IOException {
        return Files.writeString(folder.newFile().toPath(), text);
    }

    @Test
    public void duplicateBlankAndFileUnsafeStepNamesAreRejected() {
        assertThatThrownBy(() -> definition("same", "same")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("two steps called 'same'");
        for (String bad : List.of("", " ", "a/b", "a\b", "c:d", "e*", "tab\there")) {
            assertThatThrownBy(() -> definition(bad)).as(bad).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("step name");
        }
        assertThatThrownBy(() -> definition((String) null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("step name");
    }

    @Test
    public void anEmptyListEntryNamesThePhase() throws IOException {
        Path file = yaml("name: w\nphases:\n  prepare:\n    -\n");
        assertThatThrownBy(() -> WorkflowDefinition.load(file)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty step in phase 'prepare'");
    }

    @Test
    public void aWhenConditionThatOverflowsFailsTheJob() throws IOException {
        RecordingStep step = new RecordingStep("guarded");
        StepRegistry registry = new StepRegistry();
        registry.register("T", params -> step);
        WorkflowDefinition definition = new WorkflowDefinition("w", null, List.of(new StepDefinition(
                "guarded", "T", Phase.PREPARE, Map.of(),
                Map.of("property", "x", "operator", "matches", "value", "(a|b)*"))));
        Path input = Files.writeString(folder.newFile("in.pdf").toPath(), "x");
        Job job = TestJobs.newJob(folder.getRoot().toPath(), input);
        job.properties().put("x", "a".repeat(200_000));
        new WorkflowEngine(definition, registry, folder.newFolder("error").toPath(),
                TickingClock.oneSecondTicks()).run(job);
        assertThat(job.state()).isEqualTo(JobState.ERROR);
        assertThat(job.errorMessage()).contains("StackOverflowError");
    }
}
