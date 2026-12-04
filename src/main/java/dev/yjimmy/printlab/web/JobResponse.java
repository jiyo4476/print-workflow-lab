package dev.yjimmy.printlab.web;

import dev.yjimmy.printlab.store.StoredJob;
import dev.yjimmy.printlab.workflow.JobState;
import dev.yjimmy.printlab.workflow.JobSummary;
import dev.yjimmy.printlab.workflow.Phase;
import dev.yjimmy.printlab.workflow.StepRecord;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A job in the API. It's the same as {@code job.json} plus {@code createdAt}, which the database
 * keeps for the ordering. This record is the response contract: {@code fixtures/api/job.json}
 * pins its shape.
 */
record JobResponse(
        String id,
        JobState state,
        Phase phase,
        String currentStep,
        String errorMessage,
        Map<String, String> properties,
        int documentCount,
        List<StepRecord> steps,
        Instant createdAt) {

    /**
     * A Windows drive or UNC path, or a Unix absolute path with at least one more segment. Folder
     * names may hold spaces, so a match runs on to the last separator; it can take words with it,
     * which is the safe way to be wrong. Error messages also name PDF keys ({@code /Filter and
     * /DecodeParms}), so a Unix path's first folder can't hold a space and no folder can end in
     * one. A Unix path whose top folder has a space in its name is therefore missed.
     */
    private static final Pattern SERVER_PATH = Pattern.compile(
            "(?:[A-Za-z]:|\\\\\\\\[^\\\\/\\s]+)[\\\\/](?:[^\\\\/:*?\"<>|\\r\\n]+[\\\\/])*[^\\s\\\\/:*?\"<>|]*"
            + "|(?<![\\w.])/[^\\s/:*?\"<>|]+/(?:[^/:*?\"<>|\\r\\n]*[^\\s/:*?\"<>|]/)*"
            + "[^\\s/:*?\"<>|]*");

    static JobResponse of(StoredJob job) {
        JobSummary s = job.summary();
        // WriteOutput records the folder it wrote to, an absolute path on the server.
        Map<String, String> properties = new LinkedHashMap<>(s.properties());
        properties.remove("outputDir");
        return new JobResponse(s.id(), s.state(), s.phase(), s.currentStep(),
                scrub(s.errorMessage()), properties, s.documentCount(), s.steps(),
                job.createdAt());
    }

    /**
     * The error message with server file paths replaced by {@code <path>}. Step errors often name
     * the file they failed on, and that reveals the server's folder layout. The stored job keeps
     * the full message.
     */
    static String scrub(String message) {
        if (message == null) {
            return null;
        }
        return SERVER_PATH.matcher(message).replaceAll("<path>");
    }
}
