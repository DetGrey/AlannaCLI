# Agent instructions

## Alanna CLI

This repository contains Alanna CLI, a command-line tool that compares a Jetpack Compose screen with its Figma or Penpot design without building the app. It reports layout, spacing, sizing and styling differences with file, line and column.

Run it from the repository root:

```sh
./alanna check <path/to/Screen.kt> figma/<screen>.json --json
```

- The Figma designs are already saved as local JSON files in `figma/`. Do not export or fetch them. No Figma token or network access is needed.
- Alanna only reads files. It does not change code, so make the fixes yourself and run it again to check them.
- Use `-c <ComposableName>` if the file contains more than one screen-level composable and the wrong one is picked.
- Always use one-off runs with `--json`. Do not use `--watch`: it never exits.

### Output

`--json` prints one JSON object:

```json
{"status":"fail","provider":"figma","errors":1,"warnings":0,"notCompared":3,"diagnostics":[{"rule":"...","severity":"ERROR","file":"...","line":42,"col":13,"expected":"16dp","actual":"24dp","designId":"1:23","designName":"Title"}]}
```

- `status` is `ok`, `warning` or `fail`.
- `provider` is `"figma"` or `"penpot"` (auto-detected from the URL or JSON file).
- Each diagnostic has a rule id, a severity and a source location. `expected` is the design value and `actual` is the Compose value. `message` appears when there is no expected/actual pair.
- `notCompared` counts values that could not be compared because one side is unknown, e.g. a theme colour Alanna could not resolve. They are not differences. Add `--verbose` to get them as `notComparedValues`, each with `property`, `reason`, location and design layer (`designId`, `designName`).

### Exit codes

- `0`: no errors (warnings may be present)
- `1`: validation errors found
- `2`: the tool could not run (invalid arguments, unreadable file, Java not found). A message that starts with `Internal error in Alanna` is an error in the tool, so do not change the code because of it. Add `--verbose` to see where it happened
