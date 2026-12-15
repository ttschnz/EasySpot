#!/usr/bin/env bash
# Rebuilds the checked-out branch on top of a new upstream commit and leaves
# the result as a detached HEAD. Walking the branch's own first-parent history
# (the commits upstream lacks), oldest first:
#   - a merge is redone with the same merged commit, so merged branches are
#     never rewritten; it is dropped once upstream contains that commit, or
#     when it no longer changes anything (e.g. upstream squash-merged it)
#   - any other commit is cherry-picked; it is dropped if it became empty
# Stops with an error at the first conflict, leaving the work tree clean.
#
# usage: rebuild-on-upstream.sh UPSTREAM_REF

set -euo pipefail

upstream=${1:?usage: rebuild-on-upstream.sh UPSTREAM_REF}
upstream=$(git rev-parse --verify "$upstream^{commit}")
branch=$(git rev-parse --verify HEAD)

mapfile -t own < <(git rev-list --reverse --first-parent "$branch" "^$upstream")

fail() {
    echo "::error::$1"
    git status --short | sed 's/^/  /'
    exit 1
}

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
        if git merge-base --is-ancestor "$merged" HEAD; then
            echo "  dropped  $subject (upstream contains ${merged:0:7})"
            continue
        fi
        if ! GIT_AUTHOR_NAME=$(git log -1 --format=%an "$commit") \
             GIT_AUTHOR_EMAIL=$(git log -1 --format=%ae "$commit") \
             GIT_AUTHOR_DATE=$(git log -1 --format=%aD "$commit") \
             git merge -q --no-ff --no-edit -m "$(git log -1 --format=%B "$commit")" "$merged" >/dev/null 2>&1; then
            files=$(git diff --name-only --diff-filter=U | paste -sd ' ')
            git merge --abort
            fail "Conflict re-merging ${merged:0:7} ('$subject') on upstream ${upstream:0:7} in: $files"
        fi
        if [ "$(git rev-parse 'HEAD^{tree}')" = "$(git rev-parse 'HEAD^1^{tree}')" ]; then
            git reset -q --hard HEAD^1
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
