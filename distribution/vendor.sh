#!/bin/sh
# Copies the current Alanna CLI build into a project repository, e.g. a test repo's *-alanna branch.
#
# Usage (from AlannaCLI/, after `./gradlew :cli:installDist`):
#   sh distribution/vendor.sh <path-to-repo>
#
# Result in <path-to-repo>:
#   alanna, alanna.bat, alanna.ps1  launchers that find Java (distribution/alanna*)
#   tools/alanna/        the installDist output (bin/, lib/), replaced in full on every run
#   AGENTS.md            instructions for AI coding agents (not overwritten if it already exists)
#   ALANNA_QUICKSTART.md one-page usage guide for developers (distribution/QUICKSTART.md)
#   .gitattributes       line-ending rules so the Unix scripts keep LF endings
#
# The script only stages the launcher files with the executable bit when the target is a
# git repository. It never commits.
set -eu

if [ $# -ne 1 ]; then
    echo "usage: sh distribution/vendor.sh <path-to-repo>" >&2
    exit 2
fi

SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
ALANNA_DIR=$(dirname -- "$SCRIPT_DIR")
INSTALL_DIR="$ALANNA_DIR/cli/build/install/alanna"
TARGET=$(CDPATH='' cd -- "$1" && pwd)

if [ ! -f "$INSTALL_DIR/bin/alanna" ]; then
    echo "vendor.sh: $INSTALL_DIR is missing. Run ./gradlew :cli:installDist first." >&2
    exit 2
fi

# 1. Replace the tool build in full so no jars from an older version remain.
rm -rf "$TARGET/tools/alanna"
mkdir -p "$TARGET/tools"
cp -R "$INSTALL_DIR" "$TARGET/tools/alanna"

# 2. Launchers at the repository root.
cp "$SCRIPT_DIR/alanna" "$SCRIPT_DIR/alanna.bat" "$SCRIPT_DIR/alanna.ps1" "$TARGET/"
chmod +x "$TARGET/alanna" "$TARGET/tools/alanna/bin/alanna"

# 3. Agent instructions, kept if the repository already has its own.
if [ -e "$TARGET/AGENTS.md" ]; then
    echo "vendor.sh: kept existing AGENTS.md (compare with distribution/AGENTS.md)"
else
    cp "$SCRIPT_DIR/AGENTS.md" "$TARGET/AGENTS.md"
fi

# 4. Developer quickstart, replaced on every run so it matches the copied version.
cp "$SCRIPT_DIR/QUICKSTART.md" "$TARGET/ALANNA_QUICKSTART.md"

# 5. Line-ending rules, appended once.
ATTRIBUTES="$TARGET/.gitattributes"
touch "$ATTRIBUTES"
for rule in \
    "alanna text eol=lf" \
    "tools/alanna/bin/alanna text eol=lf" \
    "*.bat text eol=crlf" \
    "*.jar binary"
do
    grep -qxF "$rule" "$ATTRIBUTES" || printf '%s\n' "$rule" >> "$ATTRIBUTES"
done

# 6. Executable bit in git, so macOS users do not need chmod after cloning.
if git -C "$TARGET" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    git -C "$TARGET" add --chmod=+x alanna tools/alanna/bin/alanna
    echo "vendor.sh: staged alanna and tools/alanna/bin/alanna as executable (not committed)"
else
    echo "vendor.sh: $TARGET is not a git repository yet. After git init, run:"
    echo "  git add --chmod=+x alanna tools/alanna/bin/alanna"
fi

VERSION=$(ls "$TARGET/tools/alanna/lib" | sed -n 's/^cli-\(.*\)\.jar$/\1/p')
echo "vendor.sh: Alanna $VERSION copied to $TARGET"
