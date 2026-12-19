package dev.mokksy.docs.mokksy.quickstart;

import org.junit.jupiter.api.Test;

class QuickStartTest {
    @Test
    void javaExampleRuns() throws Exception {
        // [CLIENT-30, SRV-73]
        MockTest.main(new String[0]);
    }
}
