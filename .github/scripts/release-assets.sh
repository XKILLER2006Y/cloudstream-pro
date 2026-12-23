#!/usr/bin/env bash
# Release asset helpers shared by .github/workflows/release.yml.
#
# Sourced by the publish job and exercised by JVM regression tests with a fake
# `gh` function so upload/verification failure paths can be tested safely.

verify_uploaded_assets() {
  local tag="$1" asset_dir="$2"
  local release_id name file expected actual found=0
  release_id=$(gh release view "$tag" --json databaseId --jq .databaseId) || return 1
  for file in "$asset_dir"/*; do
    [ -f "$file" ] || continue
    found=1
    name=$(basename "$file")
    expected=$(sha256sum "$file" | awk '{print $1}') || return 1
    actual=$(gh api "repos/${GITHUB_REPOSITORY}/releases/${release_id}/assets" --paginate \
      --jq ".[] | select(.name == \"${name}\") | .digest // empty" | head -n 1) || return 1
    if printf '%s' "$actual" | grep -q '^sha256:'; then
      if [ "${actual#sha256:}" != "$expected" ]; then
        echo "::error::Uploaded asset ${name} digest mismatch (got ${actual}, expected sha256:${expected})" >&2
        return 1
      fi
    else
      rm -rf verify-assets
      mkdir -p verify-assets || return 1
      if ! gh release download "$tag" --pattern "$name" --dir verify-assets; then
        echo "::error::Could not download uploaded asset ${name} for verification" >&2
        return 1
      fi
      if [ ! -f "verify-assets/${name}" ] || \
        [ "$(sha256sum "verify-assets/${name}" | awk '{print $1}')" != "$expected" ]; then
        echo "::error::Uploaded asset ${name} failed checksum verification" >&2
        return 1
      fi
    fi
  done
  if [ "$found" -ne 1 ]; then
    echo "::error::No files found to verify in ${asset_dir}" >&2
    return 1
  fi
  echo "Verified uploaded assets for ${tag}"
  return 0
}

_delete_staged_assets() {
  local tag="$1"
  shift
  local name
  for name in "$@"; do
    gh release delete-asset "$tag" "$name" --yes >/dev/null 2>&1 || true
  done
}

_rename_staged_asset() {
  local release_id="$1" staged_name="$2" final_name="$3"
  local asset_id attempt delay
  delay="${RELEASE_ASSET_RETRY_DELAY:-2}"
  attempt=1
  while [ "$attempt" -le 5 ]; do
    asset_id=$(gh api "repos/${GITHUB_REPOSITORY}/releases/${release_id}/assets" --paginate \
      --jq ".[] | select(.name == \"${staged_name}\") | .id" | head -n 1) || asset_id=""
    if [ -n "$asset_id" ] && gh api --method PATCH \
      "repos/${GITHUB_REPOSITORY}/releases/assets/${asset_id}" \
      -f "name=${final_name}" >/dev/null; then
      return 0
    fi
    if [ "$attempt" -lt 5 ] && [ "$delay" != "0" ]; then
      sleep "$delay"
    fi
    attempt=$((attempt + 1))
  done
  return 1
}

# Replaces every asset on an existing release without deleting the published
# assets first. Replacements are uploaded under unique temporary names and
# verified there; only then are old assets removed and staged assets renamed
# into place. Upload or verification failure cleans up the staged copies and
# leaves the release untouched.
replace_existing_release_assets() {
  local tag="$1" asset_dir="$2"
  local release_id suffix stage_dir file name staged_name old target obsolete old_present i
  local -a old_assets=() target_names=() staged_names=()

  release_id=$(gh release view "$tag" --json databaseId --jq .databaseId) || return 1
  while IFS= read -r name; do
    if [ -n "$name" ]; then old_assets+=("$name"); fi
  done < <(gh release view "$tag" --json assets --jq '.assets[].name') || return 1

  suffix="staged-${GITHUB_RUN_ID:-local}-$(date +%s%N)"
  stage_dir=$(mktemp -d) || return 1
  for file in "$asset_dir"/*; do
    [ -f "$file" ] || continue
    name=$(basename "$file")
    staged_name="${name}.${suffix}"
    if ! cp "$file" "$stage_dir/$staged_name"; then
      rm -rf "$stage_dir"
      return 1
    fi
    target_names+=("$name")
    staged_names+=("$staged_name")
  done
  if [ "${#target_names[@]}" -eq 0 ]; then
    echo "::error::No release assets found in ${asset_dir}" >&2
    rm -rf "$stage_dir"
    return 1
  fi

  if ! gh release upload "$tag" "$stage_dir"/*; then
    _delete_staged_assets "$tag" "${staged_names[@]}"
    rm -rf "$stage_dir"
    echo "::error::Staged asset upload failed; existing assets for ${tag} were left untouched" >&2
    return 1
  fi
  if ! verify_uploaded_assets "$tag" "$stage_dir"; then
    _delete_staged_assets "$tag" "${staged_names[@]}"
    rm -rf "$stage_dir"
    echo "::error::Staged asset verification failed; existing assets for ${tag} were left untouched" >&2
    return 1
  fi

  # All replacements are uploaded and verified; remove assets that are not
  # part of the new set before swapping the rest one by one.
  for old in "${old_assets[@]}"; do
    obsolete=true
    for target in "${target_names[@]}"; do
      if [ "$old" = "$target" ]; then obsolete=false; break; fi
    done
    if [ "$obsolete" = "true" ]; then
      if ! gh release delete-asset "$tag" "$old" --yes; then
        _delete_staged_assets "$tag" "${staged_names[@]}"
        rm -rf "$stage_dir"
        echo "::error::Failed removing obsolete asset ${old}; existing target assets for ${tag} were left untouched" >&2
        return 1
      fi
    fi
  done

  for ((i = 0; i < ${#target_names[@]}; i++)); do
    target="${target_names[$i]}"
    staged_name="${staged_names[$i]}"
    old_present=false
    for old in "${old_assets[@]}"; do
      if [ "$old" = "$target" ]; then old_present=true; break; fi
    done
    if [ "$old_present" = "true" ]; then
      if ! gh release delete-asset "$tag" "$target" --yes; then
        echo "::error::Failed removing old asset ${target}; verified staged assets remain on ${tag}" >&2
        rm -rf "$stage_dir"
        return 1
      fi
    fi
    if ! _rename_staged_asset "$release_id" "$staged_name" "$target"; then
      echo "::error::Failed renaming verified staged asset ${staged_name} to ${target}; it remains uploaded on ${tag}" >&2
      rm -rf "$stage_dir"
      return 1
    fi
  done

  rm -rf "$stage_dir"
  echo "Replaced assets on ${tag} after staging and verification"
  return 0
}
