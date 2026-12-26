# shellcheck shell=bash
# Registry lookups shared by the publish and release scripts. Source this file.
digest_of() { docker buildx imagetools inspect "$1" --format '{{ json .Manifest }}' | jq -r .digest; }

# Prints nothing when the tag does not exist. Any other registry failure stops the caller.
existing_digest() {
  local digest errors
  errors=$(mktemp)
  if digest=$(digest_of "$1" 2> "$errors"); then
    echo "$digest"
  elif ! grep -Fq "$1: not found" "$errors"; then
    echo "::error::Could not read $1 from the registry. Try again when it answers." >&2
    cat "$errors" >&2
    rm -f -- "$errors"
    return 1
  fi
  rm -f -- "$errors"
}
