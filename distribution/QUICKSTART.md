# Alanna CLI – Quickstart

Alanna compares a Jetpack Compose screen with its Figma design without building the app. It reads the Kotlin source and a Figma export and lists the differences in layout, spacing, sizing and styling, with the file, line and column where each one is.

## Run it

Open Android Studio's terminal in the project root.

**Watch mode** re-checks every time you save the file (or another file the screen uses):

```sh
./alanna app/src/main/java/<path>/<Screen>.kt figma/<screen>.json --watch
```

Stop it with `Ctrl+C`.

**One-off run:**

```sh
./alanna app/src/main/java/<path>/<Screen>.kt figma/<screen>.json
```

The Figma design is stored locally in `figma/`. You don't need a Figma token or network access.

## Read the output

Each finding is one line:

```text
app/src/main/java/com/example/ProfileScreen.kt:42:9: [ERROR: PADDING_TOP_MISMATCH] Expected 16dp top padding, found 20dp. (Figma: Header [1:340])

Summary: 1 error, 0 warnings.
```

- **`file:line:column`** is a link in Android Studio's terminal. Click it (or Cmd+click) to jump to the code.
- **Expected** is the value in Figma. **Found** is the value in your Compose code.
- **`(Figma: Header [1:340])`** is the name and id of the matching Figma layer.
- **ERROR** means the code differs from the design. **WARNING** points to code that may cause problems, such as a hardcoded `Modifier.offset` or a `.dp` text size.
- Differences below **1 dp** are ignored. A difference of exactly 1 dp is reported.
- **`N values not compared`** in the summary counts values Alanna could not read on one side, such as a theme colour it could not resolve. Add `--verbose` to list them.

## Options

| Option | What it does |
|---|---|
| `--watch` | Re-check on every save |
| `-c <Name>` | Pick the composable to check if the file has more than one screen-level composable |
| `--tolerance <dp>` | Change the allowed difference (default `0.9`) |
| `--json` | Machine-readable output, intended for AI agents |
| `--no-color` | Plain text without colors |
| `--verbose` | List the values that were not compared |

## With an AI agent

`AGENTS.md` in the project root tells AI coding agents how to run Alanna. Agents should use one-off runs with `--json`, not `--watch`.

## Not checked yet

Shadows and elevation, text alignment, max lines and text overflow, and gradients are not compared yet. A screen with no findings can still differ from the design in these areas.
