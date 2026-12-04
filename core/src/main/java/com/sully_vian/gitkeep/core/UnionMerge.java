package com.sully_vian.gitkeep.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffAlgorithm;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.MergeAlgorithm;
import org.eclipse.jgit.merge.MergeChunk;
import org.eclipse.jgit.merge.MergeResult;
import org.jspecify.annotations.Nullable;

/**
 * Finishes a merge that stopped on conflicts, so that a sync never stops on
 * one and never loses text:
 * <ul>
 * <li>a text file changed on both sides, whatever its extension, gets the
 * lines of both, this side's first, without conflict markers: git's "union"
 * merge, which JGit 5.13 doesn't apply from ".gitattributes";
 * <li>a file edited on one side and deleted on the other is kept, edited;
 * <li>a binary file changed on both sides keeps this side's version: its
 * bytes can't be joined.
 * </ul>
 */
final class UnionMerge {

    /**
     * What was decided, by file name, each list sorted.
     *
     * @param joined      text files that got the lines of both sides
     * @param keptDeleted files kept, with their edit, though deleted on one side
     * @param keptOurs    files that kept this side's version
     */
    record Decisions(List<String> joined, List<String> keptDeleted, List<String> keptOurs) {

        boolean isEmpty() {
            return joined.isEmpty() && keptDeleted.isEmpty() && keptOurs.isEmpty();
        }
    }

    private UnionMerge() {
    }

    /**
     * Resolves every conflicted file of a merge in progress, in the work tree and
     * in the index. The merge commit is left to the caller.
     */
    static Decisions resolve(Repository repository) throws IOException, GitAPIException {
        // the three versions of each conflicted file: base, ours, theirs
        Map<String, @Nullable ObjectId[]> stages = new TreeMap<>();
        DirCache cache = repository.readDirCache();
        for (int i = 0; i < cache.getEntryCount(); i++) {
            DirCacheEntry entry = cache.getEntry(i);
            int stage = entry.getStage();
            if (stage == DirCacheEntry.STAGE_0) {
                continue;
            }
            stages.computeIfAbsent(entry.getPathString(), path -> new ObjectId[3])[stage - 1] = entry.getObjectId();
        }

        List<String> joined = new ArrayList<>();
        List<String> keptDeleted = new ArrayList<>();
        List<String> keptOurs = new ArrayList<>();
        Path workTree = repository.getWorkTree().toPath();
        AddCommand add = Git.wrap(repository).add();
        for (Map.Entry<String, @Nullable ObjectId[]> entry : stages.entrySet()) {
            String path = entry.getKey();
            @Nullable
            ObjectId[] ids = entry.getValue();
            ObjectId base = ids[0];
            ObjectId ours = ids[1];
            ObjectId theirs = ids[2];
            byte[] content;
            if (ours != null && theirs != null) {
                byte[] baseBytes = bytes(repository, base);
                byte[] oursBytes = bytes(repository, ours);
                byte[] theirsBytes = bytes(repository, theirs);
                // binary as git sees it: a NUL byte near the start
                if (RawText.isBinary(baseBytes) || RawText.isBinary(oursBytes) || RawText.isBinary(theirsBytes)) {
                    content = oursBytes;
                    keptOurs.add(path);
                } else {
                    content = union(baseBytes, oursBytes, theirsBytes);
                    joined.add(path);
                }
            } else if (ours != null || theirs != null) {
                content = bytes(repository, ours != null ? ours : theirs);
                keptDeleted.add(path);
            } else {
                // deleted on both sides: no conflict git would report
                continue;
            }
            Path file = workTree.resolve(path);
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(file, content);
            add.addFilepattern(path);
        }
        if (!stages.isEmpty()) {
            add.call();
        }
        return new Decisions(Collections.unmodifiableList(joined), Collections.unmodifiableList(keptDeleted),
                Collections.unmodifiableList(keptOurs));
    }

    /**
     * The lines of both sides: where they changed the same lines, this side's
     * lines, then the other side's. Every line ends with a newline.
     */
    static byte[] union(byte[] base, byte[] ours, byte[] theirs) throws IOException {
        MergeAlgorithm algorithm = new MergeAlgorithm(
                DiffAlgorithm.getAlgorithm(DiffAlgorithm.SupportedAlgorithm.HISTOGRAM));
        MergeResult<RawText> result = algorithm.merge(RawTextComparator.DEFAULT,
                new RawText(base), new RawText(ours), new RawText(theirs));
        List<RawText> sequences = result.getSequences();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (MergeChunk chunk : result) {
            // a conflict is two chunks: this side's range, then the other's
            RawText text = sequences.get(chunk.getSequenceIndex());
            for (int line = chunk.getBegin(); line < chunk.getEnd(); line++) {
                text.writeLine(out, line);
                out.write('\n');
            }
        }
        return out.toByteArray();
    }

    /** A blob's bytes; nothing for a missing version. */
    private static byte[] bytes(Repository repository, @Nullable ObjectId id) throws IOException {
        return id == null ? new byte[0] : repository.open(id).getBytes();
    }

    /**
     * The merge commit's message: "Merge remote changes", then one line per file
     * the merge decided about.
     */
    static String message(String subject, Decisions decisions) {
        if (decisions.isEmpty()) {
            return subject;
        }
        StringBuilder message = new StringBuilder(subject).append("\n\n");
        for (String path : decisions.joined()) {
            message.append("Join ").append(path).append('\n');
        }
        for (String path : decisions.keptDeleted()) {
            message.append("Keep ").append(path).append(", deleted on one side\n");
        }
        for (String path : decisions.keptOurs()) {
            message.append("Keep ").append(path).append(", this side's version\n");
        }
        return message.toString();
    }
}
