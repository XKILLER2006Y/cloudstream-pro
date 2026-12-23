#!/usr/bin/env bash
set -euo pipefail

SCRIPT="$1"
source "$SCRIPT"

declare -A NAME_BY_ID=()
declare -A DIGEST_BY_ID=()
declare -A CONTENT_BY_ID=()
NEXT_ID=100
FAIL_LISTING=0
FAIL_UPLOAD=0
FAIL_DOWNLOAD=0
CORRUPT_UPLOAD=0
FAIL_PATCH_NEW=""
FAIL_PATCH_NEW_EQUALS=""
FAIL_PATCH_CURRENT_PREFIX=""
FAIL_DELETE_MATCH=""

fail() { echo "TEST FAIL: $*" >&2; exit 1; }

reset_state() {
  NAME_BY_ID=()
  DIGEST_BY_ID=()
  CONTENT_BY_ID=()
  NEXT_ID=100
  FAIL_LISTING=0
  FAIL_UPLOAD=0
  FAIL_DOWNLOAD=0
  CORRUPT_UPLOAD=0
  FAIL_PATCH_NEW=""
  FAIL_PATCH_NEW_EQUALS=""
  FAIL_PATCH_CURRENT_PREFIX=""
  FAIL_DELETE_MATCH=""
}

id_for_name() {
  local wanted="$1" id
  for id in "${!NAME_BY_ID[@]}"; do
    if [ "${NAME_BY_ID[$id]}" = "$wanted" ]; then
      printf '%s\n' "$id"
      return 0
    fi
  done
  return 1
}

add_asset() {
  local name="$1" id="${2:-}" digest="${3:-}" content="${4:-}"
  if [ -z "$id" ]; then id="$NEXT_ID"; fi
  if [ -z "$digest" ]; then digest="sha256:$(printf '%s' "$name" | sha256sum | awk '{print $1}')"; fi
  NAME_BY_ID[$id]="$name"
  DIGEST_BY_ID[$id]="$digest"
  CONTENT_BY_ID[$id]="$content"
  if [ "$id" -ge "$NEXT_ID" ]; then NEXT_ID=$((id + 1)); fi
}

upload_one() {
  local file="$1" name digest
  name=$(basename "$file")
  digest="sha256:$(sha256sum "$file" | awk '{print $1}')"
  if [ "$CORRUPT_UPLOAD" = 1 ]; then
    digest="sha256:$(printf 'corrupt' | sha256sum | awk '{print $1}')"
  fi
  add_asset "$name" "" "$digest" "$file"
}

gh() {
  if [ "${1:-}" = "release" ]; then
    local sub="${2:-}"
    shift 2
    case "$sub" in
      view)
        printf '9001\n'
        return 0
        ;;
      upload)
        local tag="$1"
        shift
        if [ "$FAIL_UPLOAD" = 1 ]; then
          upload_one "$1"
          return 1
        fi
        local f
        for f in "$@"; do upload_one "$f"; done
        return 0
        ;;
      delete-asset)
        local tag="$1" name="$2"
        if [ -n "$FAIL_DELETE_MATCH" ] && [[ "$name" == *"$FAIL_DELETE_MATCH"* ]]; then
          return 1
        fi
        local id
        id=$(id_for_name "$name") || return 1
        unset 'NAME_BY_ID[$id]' 'DIGEST_BY_ID[$id]' 'CONTENT_BY_ID[$id]'
        return 0
        ;;
      download)
        local tag="$1"
        shift
        local pattern="" dir=""
        while [ $# -gt 0 ]; do
          case "$1" in
            --pattern) pattern="$2"; shift 2 ;;
            --dir) dir="$2"; shift 2 ;;
            *) shift ;;
          esac
        done
        if [ "$FAIL_DOWNLOAD" = 1 ]; then return 1; fi
        local id
        id=$(id_for_name "$pattern") || return 1
        cp "${CONTENT_BY_ID[$id]}" "$dir/$pattern" || return 1
        return 0
        ;;
    esac
    return 1
  fi
  if [ "${1:-}" = "api" ]; then
    shift
    if [ "${1:-}" = "--method" ] && [ "${2:-}" = "PATCH" ]; then
      shift 2
      local path="$1"
      shift
      local asset_id="${path##*/}" new_name=""
      while [ $# -gt 0 ]; do
        if [ "$1" = "-f" ]; then new_name="${2#name=}"; shift 2; else shift; fi
      done
      local current="${NAME_BY_ID[$asset_id]:-}"
      [ -n "$current" ] || return 1
      if [ -n "$FAIL_PATCH_CURRENT_PREFIX" ] && [[ "$current" == "$FAIL_PATCH_CURRENT_PREFIX"* ]]; then
        return 1
      fi
      if [ -n "$FAIL_PATCH_NEW_EQUALS" ] && [ "$new_name" = "$FAIL_PATCH_NEW_EQUALS" ]; then
        return 1
      fi
      if [ -n "$FAIL_PATCH_NEW" ] && [[ "$new_name" == *"$FAIL_PATCH_NEW"* ]]; then
        return 1
      fi
      local existing
      if existing=$(id_for_name "$new_name") && [ "$existing" != "$asset_id" ]; then
        return 1
      fi
      NAME_BY_ID[$asset_id]="$new_name"
      return 0
    fi
    local path="$1"
    shift
    if [ "$FAIL_LISTING" = 1 ]; then return 1; fi
    [ -n "$path" ] || return 1
    local id
    while IFS= read -r id; do
      [ -n "$id" ] || continue
      printf '%s\t%s\t%s\n' "${NAME_BY_ID[$id]}" "$id" "${DIGEST_BY_ID[$id]}"
    done < <(printf '%s\n' "${!NAME_BY_ID[@]}" | sort -n)
    return 0
  fi
  return 1
}

asset_names() {
  local id
  while IFS= read -r id; do
    [ -n "$id" ] || continue
    printf '%s\n' "${NAME_BY_ID[$id]}"
  done < <(printf '%s\n' "${!NAME_BY_ID[@]}" | sort -n) | sort
}

asset_names_ok() {
  local expected actual
  expected=$(printf '%s\n' "$@" | sort)
  actual=$(asset_names)
  [ "$actual" = "$expected" ] || fail "assets mismatch: expected [${expected//$'\n'/,}] actual [${actual//$'\n'/,}]"
}

assert_no_temp_assets() {
  local name
  for name in $(asset_names); do
    case "$name" in
      *.staged-*|*.backup-*) fail "leftover temp asset: $name" ;;
    esac
  done
}

make_file() {
  local path="$1" content="$2"
  printf '%s' "$content" > "$path"
}

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
export GITHUB_REPOSITORY="owner/repo"
export GITHUB_RUN_ID="42"
export RELEASE_ASSET_RETRY_DELAY="0"

# 1. verify: digest match with several assets listed (SIGPIPE-safe).
reset_state
make_file "$TMP/a.apk" "apk-content"
make_file "$TMP/legacy.bin" "legacy-content"
mkdir -p "$TMP/verify1"
cp "$TMP/a.apk" "$TMP/verify1/a.apk"
cp "$TMP/legacy.bin" "$TMP/verify1/legacy.bin"
add_asset "a.apk" 1 "sha256:$(sha256sum "$TMP/a.apk" | awk '{print $1}')" "$TMP/a.apk"
add_asset "junk1" 2 "" ""
add_asset "junk2" 3 "" ""
add_asset "legacy.bin" 4 "placeholder" "$TMP/legacy.bin"
DIGEST_BY_ID[4]=""
verify_uploaded_assets "pre-release" "$TMP/verify1" >/dev/null

# 2. verify: listing error fails closed.
FAIL_LISTING=1
if verify_uploaded_assets "pre-release" "$TMP/verify1" >/dev/null 2>&1; then fail "verify must fail on listing error"; fi
FAIL_LISTING=0

# 3. verify: download fallback failure fails closed.
FAIL_DOWNLOAD=1
if verify_uploaded_assets "pre-release" "$TMP/verify1" >/dev/null 2>&1; then fail "verify must fail on download error"; fi
FAIL_DOWNLOAD=0

# 4. verify: digest mismatch fails closed.
reset_state
add_asset "a.apk" 1 "sha256:$(printf 'other' | sha256sum | awk '{print $1}')" "$TMP/a.apk"
mkdir -p "$TMP/verify2"
cp "$TMP/a.apk" "$TMP/verify2/a.apk"
if verify_uploaded_assets "pre-release" "$TMP/verify2" >/dev/null 2>&1; then fail "verify must fail on digest mismatch"; fi

# 5. replace success: swap, obsolete removal, backup removal, staged cleanup.
reset_state
make_file "$TMP/old-apk" "old-apk"
make_file "$TMP/old-sums" "old-sums"
make_file "$TMP/old-obsolete" "old-obsolete"
make_file "$TMP/new-apk" "new-apk"
make_file "$TMP/new-sums" "new-sums"
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "SHA256SUMS.txt" 2 "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" "$TMP/old-sums"
add_asset "obsolete.txt" 3 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
mkdir -p "$TMP/assets1"
cp "$TMP/new-apk" "$TMP/assets1/app-prerelease-release.apk"
cp "$TMP/new-sums" "$TMP/assets1/SHA256SUMS.txt"
replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null
asset_names_ok "app-prerelease-release.apk" "SHA256SUMS.txt"
assert_no_temp_assets
APK_ID=$(id_for_name "app-prerelease-release.apk")
[ "${DIGEST_BY_ID[$APK_ID]}" = "sha256:$(sha256sum "$TMP/new-apk" | awk '{print $1}')" ] || fail "new apk digest not live"

# 6. upload failure after partial staged upload leaves old assets untouched.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "obsolete.txt" 2 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
FAIL_UPLOAD=1
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on upload error"; fi
FAIL_UPLOAD=0
asset_names_ok "app-prerelease-release.apk" "obsolete.txt"
assert_no_temp_assets

# 7. verification failure deletes staged assets and leaves old assets untouched.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "obsolete.txt" 2 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
CORRUPT_UPLOAD=1
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on verification mismatch"; fi
CORRUPT_UPLOAD=0
asset_names_ok "app-prerelease-release.apk" "obsolete.txt"
assert_no_temp_assets

# 8. backup rename failure leaves old assets untouched and cleans staged assets.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "obsolete.txt" 2 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
FAIL_PATCH_NEW=".backup-"
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on backup rename error"; fi
FAIL_PATCH_NEW=""
asset_names_ok "app-prerelease-release.apk" "obsolete.txt"
assert_no_temp_assets

# 9. first staged rename failure restores old target.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "obsolete.txt" 2 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
FAIL_PATCH_CURRENT_PREFIX="app-prerelease-release.apk.staged-"
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on staged rename error"; fi
FAIL_PATCH_CURRENT_PREFIX=""
asset_names_ok "app-prerelease-release.apk" "obsolete.txt"
assert_no_temp_assets
APK_ID=$(id_for_name "app-prerelease-release.apk")
[ "${DIGEST_BY_ID[$APK_ID]}" = "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" ] || fail "old apk not restored after rename failure"

# 10. second staged rename failure rolls back the already-swapped first target.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "SHA256SUMS.txt" 2 "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" "$TMP/old-sums"
add_asset "obsolete.txt" 3 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
FAIL_PATCH_CURRENT_PREFIX="SHA256SUMS.txt.staged-"
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on second staged rename error"; fi
FAIL_PATCH_CURRENT_PREFIX=""
asset_names_ok "app-prerelease-release.apk" "SHA256SUMS.txt" "obsolete.txt"
assert_no_temp_assets
APK_ID=$(id_for_name "app-prerelease-release.apk")
SUMS_ID=$(id_for_name "SHA256SUMS.txt")
[ "${DIGEST_BY_ID[$APK_ID]}" = "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" ] || fail "first old target not restored"
[ "${DIGEST_BY_ID[$SUMS_ID]}" = "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" ] || fail "second old target not restored"

# 11. second backup rename failure rolls back the first swapped target.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "SHA256SUMS.txt" 2 "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" "$TMP/old-sums"
add_asset "obsolete.txt" 3 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
FAIL_PATCH_NEW="SHA256SUMS.txt.backup-"
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on second backup rename error"; fi
FAIL_PATCH_NEW=""
asset_names_ok "app-prerelease-release.apk" "SHA256SUMS.txt" "obsolete.txt"
assert_no_temp_assets
APK_ID=$(id_for_name "app-prerelease-release.apk")
SUMS_ID=$(id_for_name "SHA256SUMS.txt")
[ "${DIGEST_BY_ID[$APK_ID]}" = "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" ] || fail "first old target not restored after backup failure"
[ "${DIGEST_BY_ID[$SUMS_ID]}" = "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" ] || fail "second old target restored wrong digest"

# 12. obsolete delete failure leaves new targets live, no backups/staged, reports failure.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
add_asset "obsolete.txt" 2 "sha256:$(sha256sum "$TMP/old-obsolete" | awk '{print $1}')" "$TMP/old-obsolete"
add_asset "SHA256SUMS.txt" 3 "sha256:$(sha256sum "$TMP/old-sums" | awk '{print $1}')" "$TMP/old-sums"
FAIL_DELETE_MATCH="obsolete.txt"
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must report obsolete delete failure"; fi
FAIL_DELETE_MATCH=""
asset_names_ok "app-prerelease-release.apk" "SHA256SUMS.txt" "obsolete.txt"
assert_no_temp_assets

# 13. asset listing error aborts before upload.
reset_state
add_asset "app-prerelease-release.apk" 1 "sha256:$(sha256sum "$TMP/old-apk" | awk '{print $1}')" "$TMP/old-apk"
FAIL_LISTING=1
if replace_existing_release_assets "pre-release" "$TMP/assets1" >/dev/null 2>&1; then fail "replace must fail on asset listing error"; fi
FAIL_LISTING=0
asset_names_ok "app-prerelease-release.apk"
assert_no_temp_assets

echo "ALL RELEASE-ASSET SCRIPT TESTS PASSED"
