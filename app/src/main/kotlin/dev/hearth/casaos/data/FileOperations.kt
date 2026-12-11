package dev.hearth.casaos.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A copy or move the server is working through, as its message bus reports it (`casaos:file:operate`). CasaOS
 * runs them one at a time, in the order they were asked for, and doesn't say which request started which.
 */
data class ServerOperation(
    val id: String,
    /** "copy" or "move". */
    val type: String,
    /** The folder the items go into. */
    val to: String,
    val processed: Long,
    val total: Long,
    val finished: Boolean,
    /** STARTING, PROCESSING, FINISHED, or on ReCasaOS FAILED. */
    val status: String,
    /** ReCasaOS's short code for why a FAILED operation stopped. */
    val error: String? = null,
) {
    val failed get() = status == "FAILED"
    val progress: Float? get() = if (total > 0) (processed.toFloat() / total).coerceIn(0f, 1f) else null
}

private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * The operations in one message from the bus's event socket, or null for a message that isn't about them. The
 * message is `{"name": "casaos:file:operate", "properties": {"file_operate": "<JSON>"}}`, where the JSON inside is
 * `{"state": "NORMAL", "data": [...]}`, and `data` is empty once nothing is queued.
 */
fun parseFileOperations(message: String): List<ServerOperation>? = runCatching {
    val root = lenient.parseToJsonElement(message) as? JsonObject ?: return null
    if ((root["name"] as? JsonPrimitive)?.content != FILE_OPERATE_EVENT) return null
    val inner = ((root["properties"] as? JsonObject)?.get("file_operate") as? JsonPrimitive)?.content ?: return null
    val data = (lenient.parseToJsonElement(inner) as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
    data.mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        fun str(key: String) = (o[key] as? JsonPrimitive)?.content
        fun num(key: String) = (o[key] as? JsonPrimitive)?.longOrNull ?: 0L
        ServerOperation(
            id = str("id") ?: return@mapNotNull null,
            type = str("type").orEmpty(),
            to = str("to").orEmpty(),
            processed = num("processed_size"),
            total = num("total_size"),
            finished = (o["finished"] as? JsonPrimitive)?.booleanOrNull == true,
            status = str("status").orEmpty(),
            error = str("error")?.takeIf { it.isNotBlank() },
        )
    }
}.getOrNull()

const val FILE_OPERATE_EVENT = "casaos:file:operate"

/** Where one copy or move has got to, from [OperationTracker]. */
sealed interface OperationStep {
    /** Not in the server's list yet: others may be ahead of it. */
    data object Waiting : OperationStep
    data class Running(val progress: Float?) : OperationStep
    data object Done : OperationStep
    data class Failed(val reason: String?) : OperationStep
}

/**
 * Picks one copy or move out of the server's reports, by its kind and destination, since the request that
 * started it isn't told its id. Once found, it's followed by id. Gone from the list after being seen means it
 * ended: CasaOS reports a finished operation once and then drops it, and someone may cancel it from the dashboard.
 */
class OperationTracker(private val move: Boolean, to: String) {
    private val to = to.trimEnd('/').ifEmpty { "/" }
    private var id: String? = null

    fun next(operations: List<ServerOperation>): OperationStep {
        val known = id
        val mine = if (known != null) operations.firstOrNull { it.id == known }
        else operations.firstOrNull { it.type == (if (move) "move" else "copy") && it.to.trimEnd('/').ifEmpty { "/" } == to }
            ?.also { id = it.id }
        return when {
            mine == null -> if (known != null) OperationStep.Done else OperationStep.Waiting
            mine.failed -> OperationStep.Failed(mine.error)
            mine.finished -> OperationStep.Done
            else -> OperationStep.Running(mine.progress)
        }
    }
}
