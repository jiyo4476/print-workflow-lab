package dev.yjimmy.printlab.store;

import static org.junit.Assert.assertEquals;

import dev.yjimmy.printlab.steps.IndexErrors;
import org.junit.Test;

public class ColumnsLimitTest {

    /** The splitters mark exactly the values the database would cut short. */
    @Test
    public void splittersMarkValuesAtTheSameLengthTheDatabaseCuts() {
        assertEquals("IndexErrors.MAX_VALUE_LENGTH must match the prop_value column",
                Columns.PROPERTY_VALUE, IndexErrors.MAX_VALUE_LENGTH);
    }
}
