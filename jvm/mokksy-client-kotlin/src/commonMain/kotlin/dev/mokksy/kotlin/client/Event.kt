package dev.mokksy.kotlin.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** One entry of the server's journal, as returned by [MokksyServer.events]. */
public class Event private constructor(
    /** Position in the journal; grows in the order events are recorded. */
    public val seq: Long,
    /** What happened; `request` for a received request. */
    public val type: String,
    public val request: RecordedRequest,
) {
    /** As [RecordedRequest.binary]. */
    public val binary: Boolean? get() = request.binary

    override fun toString(): String = "#$seq $type $request"

    internal companion object {
        fun parse(journalJson: String): List<Event> =
            Json.parseToJsonElement(journalJson).jsonArray.map { element ->
                val wire = element.jsonObject
                Event(
                    wire.getValue("seq").jsonPrimitive.long,
                    wire.getValue("type").jsonPrimitive.content,
                    RecordedRequest(wire),
                )
            }
    }
}
