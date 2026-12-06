package dev.yjimmy.printlab.steps;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;

public class IndexErrorsTest {

    @Test
    public void aValueLongerThanTheLimitIsMarkedWithItsNameAndLength() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("accountNumber", "1".repeat(IndexErrors.MAX_VALUE_LENGTH + 1));
        props.put("name", "AVERY");

        IndexErrors.markTooLong(props);

        assertThat(props).containsEntry("indexError", "too long: accountNumber (2001 characters)");
        assertThat(props.get("accountNumber")).as("the value itself is left whole")
                .hasSize(IndexErrors.MAX_VALUE_LENGTH + 1);
    }

    @Test
    public void aValueOfExactlyTheLimitIsNotMarked() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("accountNumber", "1".repeat(IndexErrors.MAX_VALUE_LENGTH));

        IndexErrors.markTooLong(props);

        assertThat(props).doesNotContainKey("indexError");
    }

    @Test
    public void everyLongValueIsNamedAndEarlierProblemsAreKept() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("indexError", "missing: zip");
        props.put("a", "x".repeat(2500));
        props.put("b", "short");
        props.put("c", "y".repeat(3000));

        IndexErrors.markTooLong(props);

        assertThat(props.get("indexError"))
                .isEqualTo("missing: zip; too long: a (2500 characters), c (3000 characters)");
    }

    @Test
    public void aLongIndexErrorIsNotReportedAsTooLongItself() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("indexError", "z".repeat(2500));

        IndexErrors.markTooLong(props);

        assertThat(props.get("indexError")).isEqualTo("z".repeat(2500));
    }
}
