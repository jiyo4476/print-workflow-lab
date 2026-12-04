package dev.yjimmy.printlab.store;

import java.util.List;
import java.util.Map;

/**
 * Some documents together with every document of the jobs they belong to, all read in one
 * snapshot, so the ids agree even if a job is being saved at the same time.
 *
 * @param documents the documents asked for that exist, in the order asked
 * @param byJob each of those documents' job id, mapped to all that job's documents in sequence
 *     order
 */
public record DocumentSelection(List<StoredDocument> documents,
        Map<String, List<StoredDocument>> byJob) {}
