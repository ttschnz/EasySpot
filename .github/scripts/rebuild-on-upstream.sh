#!/usr/bin/env bash
# Rebuilds the checked-out branch on top of upstream and leaves the result as
# a detached HEAD, made of:
#   1. upstream;
#   2. the branch's own commits that upstream lacks (first parents, oldest
#      first). A commit is cherry-picked, and dropped if it became empty. A
#      merge is redone with the same merged commit, except merges of feature
#      branches: those of a listed branch are left to step 3, those of a
#      branch no longer listed are dropped;
#   3. a merge of each listed feature branch at its current tip, one by one in
#      the given order, so the features stay independent of each other. A
#      branch upstream already contains is skipped; one that changes nothing
#      any more (upstream squash-merged it, say) is dropped with a warning.
# Stops with an error at the first conflict, leaving the work tree clean.
#
# A merge counts as one of a feature branch when it has a "Feature-Branch:"
# trailer (step 3 adds one), when its subject is "Merge branch '<branch>'",
# or when the merged commit is part of a listed branch.
#
# usage: rebuild-on-upstream.sh UPSTREAM_REF [FEATURE_BRANCH...]
#   FEATURE_BRANCH: a branch name such as feature/x, taken from
#   refs/remotes/$FEATURE_REMOTE/<branch> (FEATURE_REMOTE defaults to origin).
#   A listed branch that does not exist is skipped with a warning, and its
#   last merge on the branch is kept.

set -euo pipefail

upstream=${1:?usage: rebuild-on-upstream.sh UPSTREAM_REF [FEATURE_BRANCH...]}
shift
upstream=$(git rev-parse --verify "$upstream^{commit}")
branch=$(git rev-parse --verify HEAD)
remote=${FEATURE_REMOTE:-origin}

fail() {
    echo "::error::$1"
    git status --short | sed 's/^/  /'
    exit 1
}

# Listed branches and their tips; a missing branch has an empty tip.
declare -A tip=()
features=()
for name in "$@"; do
    features+=("$name")
    if t=$(git rev-parse -q --verify "refs/remotes/$remote/$name^{commit}"); then
        tip[$name]=$t
    else
        tip[$name]=
        echo "::warning::Feature branch $name does not exist on $remote: keeping its last merge, if any"
    fi
done

listed() { # name -> whether it is listed
    local f
    for f in "${features[@]}"; do [ "$f" = "$1" ] && return 0; done
    return 1
}

# Which feature branch a merge belongs to (empty: none), and whether step 3
# takes care of it.
feature_of() { # merge commit, merged commit
    local name f
    name=$(git log -1 --format='%(trailers:key=Feature-Branch,valueonly)' "$1" | head -n 1)
    if [ -z "$name" ]; then
        name=$(git log -1 --format=%s "$1" | sed -n "s/^Merge branch '\([^']*\)'.*/\1/p")
        listed "$name" || name=
    fi
    if [ -z "$name" ]; then
        for f in "${features[@]}"; do
            if [ -n "${tip[$f]}" ] && git merge-base --is-ancestor "$2" "${tip[$f]}"; then
                name=$f
                break
            fi
        done
    fi
    echo "$name"
}

# Merges a commit; drops the merge again if it changes nothing. Prints
# "merged" or "empty"; on a conflict, prints the files and returns 1.
merge() { # commit, message[, author name, author email, author date]
    local commit=$1 message=$2 author=()
    [ $# -lt 5 ] || author=("GIT_AUTHOR_NAME=$3" "GIT_AUTHOR_EMAIL=$4" "GIT_AUTHOR_DATE=$5")
    if ! env "${author[@]}" \
         git merge -q --no-ff --no-edit -m "$message" "$commit" >/dev/null 2>&1; then
        git diff --name-only --diff-filter=U | paste -sd ' '
        git merge --abort
        return 1
    fi
    if [ "$(git rev-parse 'HEAD^{tree}')" = "$(git rev-parse 'HEAD^1^{tree}')" ]; then
        git reset -q --hard HEAD^1
        echo empty
    else
        echo merged
    fi
}

mapfile -t own < <(git rev-list --reverse --first-parent "$branch" "^$upstream")

git checkout -q --detach "$upstream"
echo "Rebuilding ${#own[@]} commit(s) on upstream ${upstream:0:7}"

for commit in "${own[@]}"; do
    subject=$(git log -1 --format='%h %s' "$commit")
    read -r -a parents <<<"$(git log -1 --format=%P "$commit")"

    case ${#parents[@]} in
    1)
        if git cherry-pick "$commit" >/dev/null 2>&1; then
            echo "  picked   $subject"
        elif [ -z "$(git diff --name-only --diff-filter=U)" ] && git diff --cached --quiet; then
            git cherry-pick --skip
            echo "  dropped  $subject (already upstream)"
        else
            files=$(git diff --name-only --diff-filter=U | paste -sd ' ')
            git cherry-pick --abort
            fail "Conflict replaying '$subject' on upstream ${upstream:0:7} in: $files"
        fi
        ;;
    2)
        merged=${parents[1]}
        name=$(feature_of "$commit" "$merged")
        if [ -n "$name" ] && ! listed "$name"; then
            echo "  dropped  $subject ($name is no longer listed)"
            continue
        fi
        if [ -n "$name" ] && [ -n "${tip[$name]}" ]; then
            echo "  skipped  $subject (merged again below)"
            continue
        fi
        if git merge-base --is-ancestor "$merged" HEAD; then
            echo "  dropped  $subject (upstream contains ${merged:0:7})"
            continue
        fi
        if ! result=$(merge "$merged" "$(git log -1 --format=%B "$commit")" \
            "$(git log -1 --format=%an "$commit")" "$(git log -1 --format=%ae "$commit")" \
            "$(git log -1 --format=%aD "$commit")"); then
            fail "Conflict re-merging ${merged:0:7} ('$subject') on upstream ${upstream:0:7} in: $result"
        fi
        if [ "$result" = empty ]; then
            echo "  dropped  $subject (no changes left)"
        else
            echo "  merged   $subject"
        fi
        ;;
    *)
        fail "Cannot rebuild '$subject': merges of more than two parents are not supported"
        ;;
    esac
done

done_features=()
for name in "${features[@]}"; do
    t=${tip[$name]}
    [ -n "$t" ] || continue
    if git merge-base --is-ancestor "$t" HEAD; then
        echo "  skipped  $name at ${t:0:7} (upstream contains it)"
        continue
    fi
    on="upstream ${upstream:0:7}"
    [ ${#done_features[@]} -eq 0 ] || on+=" with ${done_features[*]}"
    if ! result=$(merge "$t" "$(printf "Merge branch '%s'\n\nFeature-Branch: %s" "$name" "$name")"); then
        fail "Conflict merging $name at ${t:0:7} on $on in: $result"
    fi
    if [ "$result" = empty ]; then
        echo "::warning::$name at ${t:0:7} changes nothing on $on: if upstream took it, remove it from the feature list"
        echo "  dropped  $name at ${t:0:7} (no changes left)"
    else
        echo "  merged   $name at ${t:0:7}"
        done_features+=("$name")
    fi
done
