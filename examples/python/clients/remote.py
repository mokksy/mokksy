# snips-start: clients_remote_python
from mokksy import MokksyClient

with MokksyClient.connect("http://127.0.0.1:4242") as mokksy:
    # Register stubs and point the SDK under test at mokksy.base_url.
    mokksy.stub("GET", "/ping").reply_text("pong")
# snips-end: clients_remote_python
