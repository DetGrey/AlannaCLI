package alanna.cli

import com.github.ajalt.clikt.parameters.groups.OptionGroup
import com.github.ajalt.clikt.parameters.options.option

/**
 * The Figma options that `alanna check` and `alanna fetch` share, defined once so both commands
 * use the same names and help texts, e.g. `--node-id 1:23 --token <token>`.
 */
class FigmaOptions : OptionGroup() {

    /** The frame to use when the Figma target is a file key, e.g. `1:65` or `1-65`. */
    val nodeId by option(
        "-n", "--node-id",
        help = "Target Figma node ID (e.g. '1:65' or '1-65'), needed when the Figma target is a file key"
    )

    /** A Figma access token that is used instead of the `FIGMA_TOKEN` environment variable. */
    val token by option(
        "-t", "--token",
        help = "Figma API access token (overrides FIGMA_TOKEN environment variable)"
    )
}
