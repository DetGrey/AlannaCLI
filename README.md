# Alanna CLI

Alanna compares a Jetpack Compose screen with its Figma or Penpot design without building the app. It parses the Kotlin source and a Figma node or Penpot board, turns both into the same intermediate representation, and lists the differences in layout, spacing, sizing and styling, with the file, line and column of each one.

```text
app/src/main/java/com/example/ProfileScreen.kt:42:9: [ERROR: PADDING_TOP_MISMATCH] Expected 16dp top padding, found 20dp. (Design: Header [1:340])

Summary: 1 error, 0 warnings.
```

> **Status:** beta (`0.x.x`). The CLI options, JSON output and exit codes may still change before `1.0.0`. See [CHANGELOG.md](CHANGELOG.md).

## Quick start

**1. [Install Alanna](#install).**

**2. Add a design access token (for remote URLs).** Alanna uses it to fetch the design from a Figma or Penpot link. Skip this step if you run Alanna against a [local JSON file](#use-a-local-json-file), which needs no token.

- **Figma:** Go to **Settings > Security > Personal access tokens**, create a token with the `file_content:read` scope, and save it in `FIGMA_TOKEN`.
- **Penpot:** Open **Your account > Access tokens** in Penpot (cloud `design.penpot.app` or self-hosted), generate a token, and save it in `PENPOT_ACCESS_TOKEN`.

macOS (zsh):

```sh
echo 'export FIGMA_TOKEN="<your-token>"' >> ~/.zshrc
# or for Penpot:
echo 'export PENPOT_ACCESS_TOKEN="<your-token>"' >> ~/.zshrc
```

Windows PowerShell:

```powershell
[Environment]::SetEnvironmentVariable('FIGMA_TOKEN', '<your-token>', 'User')
# or for Penpot:
[Environment]::SetEnvironmentVariable('PENPOT_ACCESS_TOKEN', '<your-token>', 'User')
```

Open a new terminal afterwards. On Windows, restart Android Studio before you use its terminal. Treat the token like a password, and don't commit it to your repository.

**3. Run Alanna** from the root folder of your Android project with a screen and a link to its Figma frame or Penpot board (Alanna auto-detects the provider from the URL or JSON file):

```sh
# Figma frame URL
alanna check app/src/main/java/com/example/ProfileScreen.kt "https://www.figma.com/design/<key>/<name>?node-id=1-23"

# Penpot board URL (cloud or self-hosted)
alanna check app/src/main/java/com/example/ProfileScreen.kt "https://design.penpot.app/?screen=workspace&file-id=<file-uuid>&page-id=<page-uuid>&board-id=<board-uuid>"
```

- **Where does the design come from?** Alanna fetches it from the link, so you don't need to export anything. In Figma, right-click the frame and choose **Copy/Paste as > Copy link to selection**. In Penpot, select the board in the workspace and copy the browser URL (making sure it includes `file-id`, `page-id` and `board-id`, or pass `--node-id <board-uuid>`). You can also pass a [local JSON file](#use-a-local-json-file) instead of the link.
- **Who runs it?** You can, in a terminal, or your AI coding agent can, with `--json`. Both get the same findings.
- **Does it change my code?** No. Alanna only reads your files and lists the differences. You or your agent decide what to fix.

## Requirements

- Java 17 or newer for manual installs. Android Studio's bundled runtime works. Homebrew and Scoop install Java as a dependency.
- A Figma or Penpot design, either as a browser URL with an access token or as a [local JSON file](#use-a-local-json-file).

## Install

Homebrew and Scoop installs are available after the package definitions for the first packaged release are merged. You can also build from source.

### Homebrew (macOS)

```sh
brew tap detgrey/alanna https://github.com/DetGrey/AlannaCLI.git
brew install detgrey/alanna/alanna
```

To upgrade, run `brew update` followed by `brew upgrade detgrey/alanna/alanna`.

### Scoop (Windows x64)

```powershell
scoop bucket add java
scoop bucket add alanna https://github.com/DetGrey/AlannaCLI.git
scoop install alanna/alanna
```

To upgrade, run `scoop update` followed by `scoop update alanna`.

### Build from source

```sh
./gradlew :cli:installDist
```

The CLI is then in `cli/build/install/alanna/bin/` (`alanna` on macOS/Linux, `alanna.ps1` for PowerShell and `alanna.bat` for `cmd.exe` on Windows). Add that folder to your `PATH`, or copy the tool into another project with [`distribution/vendor.sh`](distribution/vendor.sh), which adds launchers that find Java on their own.

## Usage

Alanna has these commands:

```sh
alanna check <Screen.kt> <design-target> [options]  # compare a screen with its Figma or Penpot design
alanna fetch <design-target> <file.json>            # save a Figma frame or Penpot board as a local JSON file
alanna cache clear <design-url|all>                 # delete cached design responses
alanna version [--check]                            # print the version, or check for a newer one
```

`<design-target>` is a Figma URL, a Penpot workspace URL, or a Figma file key with `--node-id`. For `check`, it can also be a local Figma or Penpot JSON file (auto-detected). Remote URLs need `FIGMA_TOKEN` or `PENPOT_ACCESS_TOKEN` (see [Quick start](#quick-start)) or `--token`.

```sh
# Check a screen once
alanna check app/src/main/java/com/example/ProfileScreen.kt "https://www.figma.com/design/<key>/<name>?node-id=1-23"

# Re-check on every save
alanna check app/src/main/java/com/example/ProfileScreen.kt designs/profile.json --watch

# Machine-readable output for AI coding agents
alanna check app/src/main/java/com/example/ProfileScreen.kt designs/profile.json --json
```

Options for `alanna check`:

| Option                            | Description                                                                       |
|-----------------------------------|-----------------------------------------------------------------------------------|
| `--watch`                         | Re-check when the screen or a file it uses is saved                               |
| `-c, --composable <name>`         | Choose the composable when a file has several screen-level composables            |
| `--tolerance <dp>`                | Allowed difference for spacing, padding, sizing and corner radius (default `0.9`) |
| `--material3 <version>`           | Material 3 version, e.g. `1.3` (default: from Gradle, else `1.4`)                 |
| `--provider [figma\|penpot]`      | Override automatic provider detection (`figma` or `penpot`)                       |
| `--json`, `--format json`         | Compact JSON output for tools and AI agents (`designId`, `designName`, `provider`) |
| `--fail-on-warning`               | Exit with `1` when there are warnings                                             |
| `--dump-ir[=all\|compose\|design]` | Print the intermediate representation instead of comparing (`figma`/`penpot` aliases supported) |
| `--profile`                       | Print the time spent in each pipeline phase                                       |
| `--refresh`, `--no-cache`         | Ignore the local design cache, or don't write it to disk                          |
| `--verbose`                       | List the values not compared, pretty-print JSON, and show where an internal error happened |

Run `alanna --help` for the commands, and e.g. `alanna check --help` for the options of one command. `alanna --version` prints the version like `alanna version`.

### Open a finding in Android Studio

Each finding starts with `file:line:column`, for example `ProfileScreen.kt:42:9` with its folders in front. To go to the code:

- **Click the path** in Android Studio's terminal. If nothing happens, hold Cmd (macOS) or Ctrl (Windows) while clicking.
- **If the path is not a link,** press Shift twice and enter the file name and line, e.g. `ProfileScreen.kt:42`.

Whether the path is a link depends on the Android Studio version. Alanna prints paths relative to the folder it runs in, and JetBrains terminals link such paths in general from IntelliJ Platform 2026.1. The build number under About Android Studio starts with `AI-261` or higher in those versions.

### Use a local JSON file

A local file is useful without network access, or when a team shares one copy of the design. Save a Figma frame or Penpot board with `alanna fetch`:

```sh
alanna fetch "https://www.figma.com/design/<key>/<name>?node-id=1-23" designs/profile.json
# or from Penpot:
alanna fetch "https://design.penpot.app/?screen=workspace&file-id=<file-uuid>&page-id=<page-uuid>&board-id=<board-uuid>" designs/profile.json
```

Then pass the file to `alanna check` instead of the link. Fetching needs a [design access token](#quick-start) once. `alanna fetch` always fetches live from the API and does not use the cache. It creates missing folders and replaces an existing file. The file is not updated when the design changes, so fetch it again after a change.

### Exit codes

| Code | Meaning |
|---|---|
| `0` | No errors (warnings may be present) |
| `1` | Differences reported as errors (or warnings with `--fail-on-warning`) |
| `2` | Alanna could not run, for example an invalid argument or an unreadable file |

### Design cache

Responses from the Figma and Penpot APIs are cached on disk so repeated runs work offline: `$XDG_CACHE_HOME/alanna/` if set, otherwise `~/.cache/alanna/` on macOS and Linux, and `%LOCALAPPDATA%\alanna\cache\` on Windows. Use `--no-cache` to keep everything in memory, and `alanna cache clear <design-url>` to delete the cached responses of one frame/board (or of the whole file, when the link has no `node-id`/`board-id`). `alanna cache clear all` deletes the whole cache.

### Values not compared

When one side of a matched layer is unknown, for example a theme colour that could not be resolved or a design frame without Auto Layout / Flex, the value is not compared. The summary says how many values this applies to, and `--verbose` lists them with the reason. These values do not change the exit code.

### API connection errors

- **Expired or invalid token:** Alanna says which one it is. Create a new personal access token in Figma (Settings > Security > Personal access tokens, `FIGMA_TOKEN`) or Penpot (Your account > Access tokens, `PENPOT_ACCESS_TOKEN`) and update the environment variable.
- **Antivirus or proxy that scans HTTPS:** Alanna trusts both Java's certificates and the operating system's (Windows certificate store, macOS Keychain), so this normally works without setup. If a run still fails with `PKIX path building failed`, point Java at the system store, for example on Windows: `[Environment]::SetEnvironmentVariable('ALANNA_OPTS', '-Djavax.net.ssl.trustStoreType=Windows-ROOT', 'User')`.
- **No network,** for example in an agent sandbox: [save the frame or board as a JSON file](#use-a-local-json-file) beforehand and pass the file instead of the URL.

### Update notices

Interactive Homebrew and Scoop installs can show an upgrade notice in the terminal once every 24 hours. The check uses the published package manifest and runs alongside validation. Watch mode starts one check per session. JSON, CI, and `--no-cache` runs skip the check.

Run `alanna version --check` to check directly without a Compose file, a Figma target, or the daily reminder limit. It reports whether you are up to date, a newer package is available, or GitHub could not be checked. An unavailable check exits with code `2`.

## Try it

The repository contains a complete example: a screen from the LifeTogether app and its Figma design.

```sh
./gradlew :cli:installDist
./cli/build/install/alanna/bin/alanna check \
  cli/src/test/resources/golden/planning/project/app/src/main/java/com/example/lifetogether/ui/feature/groceryList/GroceryListScreen.kt \
  cli/src/test/resources/golden/planning/project/figma_designs/planning.json
```

The screen matches the design, so Alanna reports no differences. Change a padding or a colour in `groceryList/components/GroceryPlanning.kt` and run it again to see a finding.

## What is checked

- **Structure:** layout direction, number of children, alignment, flow layouts, conditional and repeated content
- **Spacing:** gaps between children, padding and scroll content insets
- **Sizing:** fill, hug and fixed sizes, `weight` and `aspectRatio`
- **Styling:** colours and theme tokens (light and dark), font size and weight, corner radius and borders
- **Warnings:** hardcoded `Modifier.offset`, `.dp` text sizes and redundant `Box` wrappers

Composables used by the screen are followed into other files in the same project.

When a Material 3 component leaves a value at its default, such as the border of an `OutlinedButton`, Alanna uses the default of the project's Material 3 version. It supports 1.3, 1.4 and 1.5 and reads the version from the Gradle files (`material3` or the Compose BOM), or from `--material3`. Without a version it uses 1.4, and another version uses the nearest supported one. The terminal then writes an `[INFO]` line, and the JSON output names the version in `material3`. [Material 3 default values](docs/material3-defaults.md) lists the values per version and links to where they are defined.

Alanna compares explicit text alignment and checks the axes, colours and stops of supported full-span linear gradients. Texts are paired by their text, size and position, so text that comes from data is compared too. The wording itself is not compared.

When a condition's value is written in the code, for example `Status(shown = !hidden)` after `Summary(hidden = false)`, Alanna compares the branch that is shown. Other conditions and lists keep all their alternatives. App code is never run.

Known limits:

- Layouts are read from left to right. Right-to-left layouts, for example in Arabic or Hebrew, are not supported.
- Complex paint, shadow appearance, imagery, exact rendered placement, max lines and overflow are not checked, because Alanna does not render the screen.

## Project structure

| Module          | Purpose                                                                      |
|-----------------|------------------------------------------------------------------------------|
| `core-ir`       | Shared intermediate representation and normalisation passes                  |
| `design-common` | Shared design target contracts, atomic disk cache, TLS trust and value utils |
| `compose`       | Kotlin PSI parsing and Compose-to-IR transformation                          |
| `figma`         | Figma API client, cache and Figma-to-IR transformation                       |
| `penpot`        | Penpot RPC client, cache and Penpot-to-IR transformation                     |
| `diff`          | Comparison engine, validation rules and reporters                            |
| `cli`           | Command line, pipeline orchestration and watch mode                          |

See [ARCHITECTURE.md](ARCHITECTURE.md) for where to start in each module. Run the tests with `./gradlew test` and the code checks with `./gradlew detektMain`.

## Publishing a release

1. Commit and push the release changes, including the version in `build.gradle.kts`. In Android Studio's Git Log, tag that commit with the corresponding version (for example, `v0.6.1`). Select that tag under **Tags** and choose **Push to origin**.
2. The **Build Alanna release** workflow runs the standard tests, builds the ZIP, and runs its launcher against the offline example on macOS and Windows. When both checks pass, Actions publishes the ZIP and its SHA-256 checksum as a GitHub Release. A manual run of this workflow rehearses the build without publishing.
3. Actions verifies the published assets and installs both candidate packages on their respective platforms. After both offline validation checks pass, Actions updates the Homebrew formula and Scoop manifest together in one commit on the default branch. The workflow token needs write access to that branch.

If an install check fails, the ZIP stays available on GitHub and both package definitions stay on the previous version. Rerun the failed jobs after fixing the cause. To check an existing published release, open **Actions → Update Homebrew and Scoop packages → Run workflow** and enter its tag. Select **Update both packages after the checks pass** if you also want to publish the tested definitions.

## Background

Alanna was built as the design artefact of a bachelor thesis in IT architecture, on faster feedback when building Compose UIs from Figma designs. Identifiers such as `FR-07`, `NFR-01` and `ADR-02` in the code refer to the [thesis requirements and architecture decisions](docs/requirements.md).

## License

[Apache License 2.0](LICENSE)
