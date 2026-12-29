package alanna.cli

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * JSON shape of a status line, such as a pipeline error, printed to stderr with `--json`.
 *
 * @property status Machine-readable label, e.g. `error` or `paused`.
 * @property message Text for the user.
 * @property stackTrace Where an internal error happened. Only given with `--verbose`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class JsonStatusOutput(
    val status: String,
    val message: String,
    // Left out when there is no stack trace, also by the verbose serializer that writes defaults.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val stackTrace: String? = null
)
