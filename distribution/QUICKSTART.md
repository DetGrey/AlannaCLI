# Alanna CLI – Quickstart

Alanna compares a Jetpack Compose screen with its Figma or Penpot design without building the app. It lists the differences in layout, spacing, sizing and styling, with the file, line and column where each one is.

## Run it

Open Android Studio's terminal in the project root and run:

```sh
./alanna check app/src/main/java/<path>/<Screen>.kt figma/<screen>.json
```

- **Where does the JSON file come from?** It is the Figma design, already saved in the `figma/` folder of this project. You don't need to export anything, and you don't need a Figma token or network access.
- **Who runs it?** You can, in the terminal, or your AI coding agent can. Both get the same findings.
- **Does it change my code?** No. Alanna only reads your files and lists the differences. You or your agent decide what to fix.

**Watch mode** re-checks every time you save the file (or another file the screen uses):

```sh
./alanna check app/src/main/java/<path>/<Screen>.kt figma/<screen>.json --watch
```

Stop it with `Ctrl+C`.

## Read the output

Each finding is one line:

```text
app/src/main/java/com/example/ProfileScreen.kt:42:9: [ERROR: PADDING_TOP_MISMATCH] Expected 16dp top padding, found 20dp. (Design: Header [1:340])

Summary: 1 error, 0 warnings.
```

- **`file:line:column`** is where the code is, see [Open a finding](#open-a-finding).
- **Expected** is the value in the design. **Found** is the value in your Compose code.
- **`(Design: Header [1:340])`** is the name and id of the matching design layer.
- **ERROR** means the code differs from the design. **WARNING** points to code that may cause problems, such as a hardcoded `Modifier.offset` or a `.dp` text size.
- Differences below **1 dp** are ignored. A difference of exactly 1 dp is reported.
- **`N values not compared`** in the summary counts values Alanna could not read on one side, such as a theme colour it could not resolve. Add `--verbose` to list them.

## Open a finding

- **Click the path** in Android Studio's terminal. If nothing happens, hold Cmd (macOS) or Ctrl (Windows) while clicking.
- **If the path is not a link,** press Shift twice and enter the file name and line, e.g. `ProfileScreen.kt:42`.

Whether the path is a link depends on the Android Studio version. Alanna prints paths relative to the folder it runs in, and JetBrains terminals link such paths in general from IntelliJ Platform 2026.1. The build number under About Android Studio starts with `AI-261` or higher in those versions.

## Options

Add these after `./alanna check <Screen>.kt figma/<screen>.json`:

| Option | What it does |
|---|---|
| `--watch` | Re-check on every save |
| `-c <Name>` | Pick the composable to check if the file has more than one screen-level composable |
| `--tolerance <dp>` | Change the allowed difference (default `0.9`) |
| `--json` | Machine-readable output, intended for AI agents |
| `--no-color` | Plain text without colors |
| `--verbose` | List the values that were not compared, and show where an internal error in Alanna happened |

## With an AI agent

`AGENTS.md` in the project root tells AI coding agents how to run Alanna. Agents should use one-off runs with `--json`, not `--watch`.

## Not checked yet

Shadows, the content of images, max lines and text overflow are not compared. Gradients are only compared when they are linear and span the whole element. A screen with no findings can still differ from the design in these areas.
