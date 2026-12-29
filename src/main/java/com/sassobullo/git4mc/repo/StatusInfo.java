package com.sassobullo.git4mc.repo;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * Immutable snapshot of JGit's working-tree status. The sets are defensively
 * copied so callers cannot mutate the status returned by a repository operation.
 */
public record StatusInfo(
        boolean clean,
        Set<String> added,
        Set<String> changed,
        Set<String> removed,
        Set<String> missing,
        Set<String> modified,
        Set<String> untracked,
        Set<String> untrackedFolders,
        Set<String> conflicting) {

    public StatusInfo {
        added = immutableSet(added);
        changed = immutableSet(changed);
        removed = immutableSet(removed);
        missing = immutableSet(missing);
        modified = immutableSet(modified);
        untracked = immutableSet(untracked);
        untrackedFolders = immutableSet(untrackedFolders);
        conflicting = immutableSet(conflicting);
    }

    private static Set<String> immutableSet(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new TreeSet<>(values));
    }

    public boolean isClean() {
        return clean;
    }

    public boolean isDirty() {
        return !clean;
    }

    public boolean hasUncommittedChanges() {
        return !clean;
    }

    public Set<String> getAdded() {
        return added;
    }

    public Set<String> getChanged() {
        return changed;
    }

    public Set<String> getRemoved() {
        return removed;
    }

    public Set<String> getMissing() {
        return missing;
    }

    public Set<String> getModified() {
        return modified;
    }

    public Set<String> getUntracked() {
        return untracked;
    }

    public Set<String> getUntrackedFolders() {
        return untrackedFolders;
    }

    public Set<String> getConflicting() {
        return conflicting;
    }

    /** Returns all paths reported in any uncommitted-status category. */
    public Set<String> getUncommittedChanges() {
        Set<String> result = new TreeSet<>();
        result.addAll(added);
        result.addAll(changed);
        result.addAll(removed);
        result.addAll(missing);
        result.addAll(modified);
        result.addAll(untracked);
        result.addAll(untrackedFolders);
        result.addAll(conflicting);
        return Collections.unmodifiableSet(result);
    }

    @Override
    public String toString() {
        if (clean) {
            return "working tree clean";
        }
        return "uncommitted changes: " + getUncommittedChanges();
    }
}
