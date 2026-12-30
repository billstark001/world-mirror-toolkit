package dev.worldmirror.toolkit.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

/** A recovery target must be a new sibling of its staging area, outside every input and game save. */
public final class IsolatedOutput {
    private static final Set<String> ROOTS = Set.of("saves", "downloaded_worlds");

    private IsolatedOutput() {}

    /** Resolve the actual temporary parent before opening any database snapshots. */
    public static Path temporaryDirectory(Path... inputs) throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        for (var input : inputs)
            if (input != null && temp.startsWith(input.toRealPath()))
                throw new IOException("Choose a temporary directory outside all input saves and evidence");
        return temp;
    }

    public static Path requireNew(Path output, Path... evidence) throws IOException {
        Path requested = output.toAbsolutePath();
        Path target = requested.normalize();
        Path parent = target.getParent();
        if (parent == null || !requested.getFileName().equals(target.getFileName())
                || !requested.getParent().toRealPath().equals(parent))
            throw new IOException("Choose an existing, unlinked output parent");
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Output must not already exist");
        var inputs = new ArrayList<Path>();
        for (Path input : evidence) {
            if (input != null)
                inputs.add(input.toRealPath());
        }
        for (Path folder = parent; folder != null; folder = folder.getParent()) {
            var attributes =
                    Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther())
                throw new IOException("Choose an existing, unlinked output parent");
            for (var input : inputs) {
                if (Files.isSameFile(folder, input))
                    throw new IOException("Output overlaps the source world or evidence");
            }
            if ((folder.getFileName() != null
                        && ROOTS.contains(folder.getFileName().toString().toLowerCase(Locale.ROOT)))
                    || !Files.notExists(folder.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Choose an output outside game save folders");
        }
        return target;
    }
}
