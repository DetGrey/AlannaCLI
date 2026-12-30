package alanna.cli

import com.github.ajalt.clikt.parameters.groups.OptionGroup
import com.github.ajalt.clikt.parameters.options.option

/**
 * The Figma options that `alanna check` and `alanna fetch` share, defined once so both commands
 * use the same names and help texts, e.g. `--node-id 1:23 --token <token>`.
 */
class FigmaOptions : OptionGroup() {

    /** The frame or board to use when targeting a Figma file key or Penpot board override. */
    val nodeId by option(
        "-n", "--node-id",
        help = "Target Figma node ID (e.g. '1:65' or '1-65') or Penpot board UUID override"
    )

    /** An API access token used instead of `FIGMA_TOKEN` or `PENPOT_ACCESS_TOKEN`. */
    val token by option(
        "-t", "--token",
        help = "Design API access token (overrides FIGMA_TOKEN or PENPOT_ACCESS_TOKEN environment variable)"
    )
}
