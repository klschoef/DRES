#!/usr/bin/env bash
#
# Updates this DRES clone to the latest version, builds the distribution and installs it to $DEST/dres-dist.
#
#   1. switches the clone to the default branch of origin (main for DRESNG, master for DRES) and pulls
#      the latest version
#   2. builds the distribution with `./gradlew clean distZip`
#   3. backs up the program files of $DEST/dres-dist (bin and the jars in lib) to $DEST/dres-dist-YYYYMMDD
#   4. replaces only what the distribution ships (bin, the jars and ffmpeg in lib)
#
# Everything else in $DEST/dres-dist is kept. This matters because DRES, unless config.json says otherwise,
# keeps its database (data), audit log (audit), event log (events) and preview cache (cache) in dres-dist/lib.
#
# Stop DRES before running this script. Your config.json is not touched.
#
# Usage: ./update-dresfork.sh            (install to /home/itec/klschoef/dresfork)
#        DEST=/some/dir ./update-dresfork.sh
#        BRANCH=some-branch ./update-dresfork.sh   (use another branch than the default branch of origin)
#
set -euo pipefail

DEST="${DEST:-/home/itec/klschoef/dresfork}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ZIP="$REPO/backend/build/distributions/dres-dist.zip"

# Folders DRES creates at runtime in dres-dist/lib (unless configured elsewhere). They are never removed.
RUNTIME_DIRS="data audit events cache"

# Temporary folder the new build is unpacked to; removed when the script exits.
STAGE=""
trap 'if [ -n "$STAGE" ]; then rm -rf "$STAGE"; fi' EXIT

# The whole script runs inside main(), which bash reads completely before running it. That matters
# because "git pull" below may update this very file while it runs.

log() { printf '\n==> %s\n' "$*"; }
warn() { printf 'WARNING: %s\n' "$*" >&2; }
die() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }

# Returns success if the given file or folder (including everything inside a folder) can be deleted by this user.
can_remove() {
    local path="$1" parent dir
    parent="$(dirname "$path")"
    [ -w "$parent" ] && [ -x "$parent" ] || return 1
    if [ -d "$path" ] && [ ! -L "$path" ]; then
        while IFS= read -r -d '' dir; do
            [ -r "$dir" ] && [ -w "$dir" ] && [ -x "$dir" ] || return 1
        done < <(find "$path" -type d -print0 2>/dev/null)
    fi
    return 0
}

main() {
    command -v unzip >/dev/null || die "'unzip' is not installed."
    [ -d "$DEST" ] || die "Destination folder $DEST does not exist."

    # Refuse to replace the jars of a DRES instance that is still running from the destination.
    if pgrep -f "$DEST/dres-dist/lib" >/dev/null 2>&1; then
        die "DRES is still running from $DEST/dres-dist. Stop it first, then run this script again."
    fi

    local target="$DEST/dres-dist"

    # The jars are replaced inside lib, so lib itself must be writable (checked before anything is changed).
    if [ -d "$target/lib" ] && ! { [ -w "$target/lib" ] && [ -x "$target/lib" ]; }; then
        die "$target/lib is not writable for $(id -un). Fix it with: sudo chown $(id -un) '$target/lib'"
    fi

    cd "$REPO"

    if ! git diff --quiet || ! git diff --cached --quiet; then
        die "The clone at $REPO has uncommitted changes. Commit or discard them first (see 'git status')."
    fi
    git fetch origin

    # The default branch is not the same in every repository (DRESNG: main, DRES: master); ask origin for it.
    local branch="${BRANCH:-}"
    if [ -z "$branch" ]; then
        branch="$(git ls-remote --symref origin HEAD 2>/dev/null | sed -n 's|^ref: refs/heads/\(.*\)[[:space:]]HEAD$|\1|p')"
    fi
    [ -n "$branch" ] || die "Could not determine the default branch of origin. Run the script with BRANCH=<branch>."
    git rev-parse --verify --quiet "refs/remotes/origin/$branch" >/dev/null \
        || die "Branch '$branch' does not exist on origin ($(git remote get-url origin))."

    log "Switching to $branch and pulling the latest version"
    if git rev-parse --verify --quiet "refs/heads/$branch" >/dev/null; then
        git checkout "$branch"
    else
        git checkout -b "$branch" --track "origin/$branch"
    fi
    git pull --ff-only origin "$branch"
    git log --oneline -1

    log "Building the distribution (./gradlew clean distZip)"
    ./gradlew clean distZip
    [ -f "$ZIP" ] || die "Build finished but $ZIP was not found."

    STAGE="$(mktemp -d)"
    unzip -q "$ZIP" -d "$STAGE"
    local new="$STAGE/dres-dist"
    [ -d "$new/bin" ] && [ -d "$new/lib" ] || die "$ZIP does not contain dres-dist/bin and dres-dist/lib."

    if [ ! -d "$target" ]; then
        log "Installing to $target (new installation)"
        cp -a "$new" "$target"
        chmod +x "$target/bin/"* 2>/dev/null || true
        log "Done. Installed version: $(git log --oneline -1)"
        echo "Start DRES with: $target/bin/backend <path to your config.json>"
        return
    fi
    mkdir -p "$target/lib"

    # What is replaced: bin, every jar in lib (also those of the old version, which may have other names) and
    # every other file or folder the distribution ships in lib (e.g. ffmpeg). Nothing else is touched.
    local replace=() entry name
    [ -e "$target/bin" ] && replace+=("$target/bin")
    for entry in "$target/lib/"*.jar; do
        [ -e "$entry" ] && replace+=("$entry")
    done
    for entry in "$new/lib/"*; do
        name="$(basename "$entry")"
        case " $RUNTIME_DIRS " in
            *" $name "*) die "The distribution contains lib/$name, which is a runtime folder of DRES. Refusing to replace it." ;;
        esac
        [[ "$name" == *.jar ]] && continue
        [ -e "$target/lib/$name" ] && replace+=("$target/lib/$name")
    done

    # Check that everything can be replaced before anything is changed.
    local blocked=()
    for entry in "${replace[@]}"; do
        can_remove "$entry" || blocked+=("$entry")
    done
    if [ "${#blocked[@]}" -gt 0 ]; then
        printf '\nERROR: These files cannot be replaced by %s (probably created by a DRES process started as root):\n' "$(id -un)" >&2
        printf '  %s\n' "${blocked[@]}" >&2
        printf 'Nothing has been changed. Give them back to %s and run the script again:\n  sudo chown -R %s' "$(id -un)" "$(id -un)" >&2
        printf " '%s'" "${blocked[@]}" >&2
        printf '\n' >&2
        exit 1
    fi

    local backup
    backup="$DEST/dres-dist-$(date +%Y%m%d)"
    # If the script runs more than once on the same day, keep every backup.
    [ -e "$backup" ] && backup="$backup-$(date +%H%M%S)"
    log "Backing up the program files (bin and the jars in lib) to $backup"
    mkdir -p "$backup/lib"
    [ -d "$target/bin" ] && cp -a "$target/bin" "$backup/"
    for entry in "$target/lib/"*.jar; do
        [ -e "$entry" ] && cp -a "$entry" "$backup/lib/"
    done

    log "Replacing the program files in $target"
    for entry in "${replace[@]}"; do
        rm -rf "$entry"
    done
    cp -a "$new/bin" "$target/"
    cp -a "$new/lib/." "$target/lib/"
    chmod +x "$target/bin/"* 2>/dev/null || true

    # Point out runtime folders that live inside the program folder.
    local inside=()
    for name in $RUNTIME_DIRS; do
        [ -e "$target/lib/$name" ] && inside+=("lib/$name")
    done
    if [ "${#inside[@]}" -gt 0 ]; then
        printf '\n'
        warn "These runtime folders are inside $target and were left untouched: ${inside[*]}"
        warn "Consider setting dataPath, auditLocation, eventsLocation and cache.cachePath in config.json to folders outside dres-dist."
    fi

    log "Done. Installed version: $(git log --oneline -1)"
    echo "Start DRES with: $target/bin/backend <path to your config.json>"
}

main "$@"
exit
