package dev.mokksy.docs.mokksy.clients;

import dev.mokksy.client.MokksyServer;
import org.junit.jupiter.api.Test;

class ClientsTest {
    @Test
    void firstTestRuns() throws Exception {
        // [CLIENT-40]
        FirstTest.main(new String[0]);
    }

    /** Compiled only: needs a server already listening on the documented port. */
    void connectToRemoteServer() throws Exception {
// snips-start: clients_remote_java
var mokksy = MokksyServer.connect("http://127.0.0.1:4242");
// snips-end: clients_remote_java
    }
}
