#!/usr/bin/env bash
# Release asset helpers shared by .github/workflows/release.yml.
#
# Sourced by the publish job. Verification and replacement helpers parse
# `gh api` output without short-closing pipes so `set -euo pipefail` never
# fails on SIGPIPE, and replacement keeps renamed backups until the whole swap
# succeeds so a failed rename or delete can restore the previous assets.

_list_release_assets_tsv() {
  local release_id="$1"
  gh api "repos/${GITHUB_REPOSITORY}/releases/${release_id}/assets" --paginate \
    --jq '.[] | [(.name // ""), ((.id // 0) | tostring), (.digest // "")] | @tsv'
}

_asset_id_by_name() {
  local release_id="$1" wanted="$2"
  local listing name asset_id digest
  listing=$(_list_release_assets_tsv "$release_id") || return 1
  while IFS=$'\t' read -r name asset_id digest; do
    if [ "$name" = "$wanted" ]; then
      printf '%s\n' "$asset_id"
      return 0
    fi
  done <<< "$listing"
  return 1
}

_rename_asset_name() {
  local release_id="$1" asset_id="$2" new_name="$3"
  local attempt delay
  delay="${RELEASE_ASSET_RETRY_DELAY:-2}"
  attempt=1
  while [ "$attempt" -le 5 ]; do
    if gh api --method PATCH \
      "repos/${GITHUB_REPOSITORY}/releases/assets/${asset_id}" \
      -f "name=${new_name}" >/dev/null; then
      return 0
    fi
    if [ "$attempt" -lt 5 ] && [ "$delay" != "0" ]; then
      sleep "$delay"
    fi
    attempt=$((attempt + 1))
  done
  return 1
}

_delete_asset_retry() {
  local tag="$1" name="$2"
  local attempt delay
  delay="${RELEASE_ASSET_RETRY_DELAY:-2}"
  attempt=1
  while [ "$attempt" -le 5 ]; do
    if gh release delete-asset "$tag" "$name" --yes >/dev/null 2>&1; then
      return 0
    fi
    if [ "$attempt" -lt 5 ] && [ "$delay" != "0" ]; then
      sleep "$delay"
    fi
    attempt=$((attempt + 1))
  done
  return 1
}

verify_uploaded_assets() {
  local tag="$1" asset_dir="$2"
  local release_id listing file name expected actual found=0
  local asset_name asset_id asset_digest
  release_id=$(gh release view "$tag" --json databaseId --jq .databaseId) || return 1
  listing=$(_list_release_assets_tsv "$release_id") || return 1
  for file in "$asset_dir"/*; do
    [ -f "$file" ] || continue
    found=1
    name=$(basename "$file")
    expected=$(sha256sum "$file" | awk '{print $1}') || return 1
    actual=""
    while IFS=$'\t' read -r asset_name asset_id asset_digest; do
      if [ "$asset_name" = "$name" ]; then
        actual="$asset_digest"
        break
      fi
    done <<< "$listing"
    case "$actual" in
      sha256:*)
        if [ "${actual#sha256:}" != "$expected" ]; then
          echo "::error::Uploaded asset ${name} digest mismatch (got ${actual}, expected sha256:${expected})" >&2
          return 1
        fi
        ;;
      *)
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
        ;;
    esac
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

_replace_target_backup() {
  local tag="$1" release_id="$2" target="$3" staged_name="$4" staged_id="$5"
  local old_id="$6" backup_name="$7"
  local ok=0
  if [ -n "$old_id" ]; then
    if ! _rename_asset_name "$release_id" "$staged_id" "$staged_name"; then
      echo "::error::Rollback could not free ${target} by renaming the new asset back to ${staged_name}" >&2
      return 1
    fi
    if ! _rename_asset_name "$release_id" "$old_id" "$target"; then
      echo "::error::Rollback could not restore ${target} from ${backup_name}" >&2
      return 1
    fi
  else
    if ! gh release delete-asset "$tag" "$target" --yes >/dev/null 2>&1; then
      echo "::error::Rollback could not remove ${target}" >&2
      return 1
    fi
  fi
  return 0
}

# Replaces every asset on an existing release without deleting the published
# assets first. Replacements are uploaded under unique temporary names and
# verified there; existing targets are then renamed to backup names, staged
# assets are renamed into place, and only after every swap succeeds are
# obsolete assets and backups removed. A failure during the swap restores the
# backup names and cleans up staged assets.
replace_existing_release_assets() {
  local tag="$1" asset_dir="$2"
  local release_id suffix stage_dir file name staged_name old target obsolete i j
  local old_id staged_id backup_name rollback_failed cleanup_failed digest
  local -a old_assets=() old_ids=() target_names=() staged_names=() staged_ids=()
  local -a backup_old_ids=() backup_names=() swapped_targets=()

  release_id=$(gh release view "$tag" --json databaseId --jq .databaseId) || return 1
  local listing
  listing=$(_list_release_assets_tsv "$release_id") || return 1
  while IFS=$'\t' read -r name old_id digest; do
    [ -n "$name" ] || continue
    old_assets+=("$name")
    old_ids+=("$old_id")
  done <<< "$listing"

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
  for i in "${!staged_names[@]}"; do
    if ! staged_id=$(_asset_id_by_name "$release_id" "${staged_names[$i]}"); then
      _delete_staged_assets "$tag" "${staged_names[@]}"
      rm -rf "$stage_dir"
      echo "::error::Uploaded staged asset ${staged_names[$i]} was not found after upload; existing assets for ${tag} were left untouched" >&2
      return 1
    fi
    staged_ids+=("$staged_id")
  done
  if ! verify_uploaded_assets "$tag" "$stage_dir"; then
    _delete_staged_assets "$tag" "${staged_names[@]}"
    rm -rf "$stage_dir"
    echo "::error::Staged asset verification failed; existing assets for ${tag} were left untouched" >&2
    return 1
  fi

  # Swap phase: move existing targets to backups, then staged assets into their
  # final names. Any failure rolls back completed swaps in reverse order.
  for i in "${!target_names[@]}"; do
    target="${target_names[$i]}"
    staged_name="${staged_names[$i]}"
    staged_id="${staged_ids[$i]}"
    old_id=""
    for j in "${!old_assets[@]}"; do
      if [ "${old_assets[$j]}" = "$target" ]; then
        old_id="${old_ids[$j]}"
        break
      fi
    done
    backup_name=""
    if [ -n "$old_id" ]; then
      backup_name="${target}.backup-${suffix}"
      if ! _rename_asset_name "$release_id" "$old_id" "$backup_name"; then
        rollback_failed=0
        for ((j = ${#swapped_targets[@]} - 1; j >= 0; j--)); do
          if ! _replace_target_backup "$tag" "$release_id" \
            "${swapped_targets[$j]}" "${staged_names[$j]}" "${staged_ids[$j]}" \
            "${backup_old_ids[$j]}" "${backup_names[$j]}"; then
            rollback_failed=1
          fi
        done
        if [ "$rollback_failed" -eq 0 ]; then
          _delete_staged_assets "$tag" "${staged_names[@]}"
        fi
        rm -rf "$stage_dir"
        if [ "$rollback_failed" -eq 0 ]; then
          echo "::error::Failed staging backup for ${target}; existing assets for ${tag} were preserved" >&2
        else
          echo "::error::Failed staging backup for ${target}; rollback left assets on ${tag} requiring manual inspection" >&2
        fi
        return 1
      fi
    fi
    if ! _rename_asset_name "$release_id" "$staged_id" "$target"; then
      rollback_failed=0
      if [ -n "$old_id" ] && \
        ! _rename_asset_name "$release_id" "$old_id" "$target"; then
        echo "::error::Rollback could not restore ${target} from ${backup_name}" >&2
        rollback_failed=1
      fi
      for ((j = ${#swapped_targets[@]} - 1; j >= 0; j--)); do
        if ! _replace_target_backup "$tag" "$release_id" \
          "${swapped_targets[$j]}" "${staged_names[$j]}" "${staged_ids[$j]}" \
          "${backup_old_ids[$j]}" "${backup_names[$j]}"; then
          rollback_failed=1
        fi
      done
      if [ "$rollback_failed" -eq 0 ]; then
        _delete_staged_assets "$tag" "${staged_names[@]}"
      fi
      rm -rf "$stage_dir"
      if [ "$rollback_failed" -eq 0 ]; then
        echo "::error::Failed renaming verified staged asset ${staged_name} to ${target}; previous assets for ${tag} were restored" >&2
      else
        echo "::error::Failed renaming verified staged asset ${staged_name} to ${target}; rollback left assets on ${tag} requiring manual inspection" >&2
      fi
      return 1
    fi
    swapped_targets+=("$target")
    backup_old_ids+=("$old_id")
    backup_names+=("$backup_name")
  done

  # All replacement assets are live. Remove backups and obsolete assets, trying
  # every cleanup delete even if an earlier one fails.
  cleanup_failed=0
  for backup_name in "${backup_names[@]}"; do
    if [ -n "$backup_name" ] && ! _delete_asset_retry "$tag" "$backup_name"; then
      echo "::error::Failed removing backup asset ${backup_name}; replacement assets are live on ${tag}" >&2
      cleanup_failed=1
    fi
  done
  for j in "${!old_assets[@]}"; do
    old="${old_assets[$j]}"
    obsolete=true
    for target in "${target_names[@]}"; do
      if [ "$old" = "$target" ]; then obsolete=false; break; fi
    done
    if [ "$obsolete" = "true" ]; then
      if ! _delete_asset_retry "$tag" "$old"; then
        echo "::error::Failed removing obsolete asset ${old}; replacement assets are live on ${tag}" >&2
        cleanup_failed=1
      fi
    fi
  done

  rm -rf "$stage_dir"
  if [ "$cleanup_failed" -ne 0 ]; then
    return 1
  fi
  echo "Replaced assets on ${tag} after staging, verification and rollback-protected swap"
  return 0
}
