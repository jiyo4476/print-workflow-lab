package dev.yjimmy.printlab.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.yjimmy.printlab.store.StoredDocument;
import dev.yjimmy.printlab.workflow.Document;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class OutputFilesTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static StoredDocument stored(long id, int sequence) {
        return new StoredDocument(id, "job-a", new Document(sequence,
                Path.of(sequence + ".pdf"), Map.of("queue", "standard"), sequence));
    }

    @Test
    public void documentWhoseIdIsNotAmongItsJobsHasNoFile() throws Exception {
        Path queue = Files.createDirectories(folder.getRoot().toPath().resolve("job-a/standard"));
        Files.writeString(queue.resolve("00001.pdf"), "customer 1");
        Files.writeString(queue.resolve("00002.pdf"), "customer 2");
        // The job was saved again between the two reads, so every document has a new id.
        List<StoredDocument> jobDocuments = List.of(stored(11, 1), stored(12, 2));

        assertThat(OutputFiles.locate(folder.getRoot().toPath(), stored(1, 1), jobDocuments))
                .as("never another document's file").isEmpty();
    }
}
