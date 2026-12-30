package dev.worldmirror.toolkit.dh;

import dev.worldmirror.toolkit.anvil.WorldSaveVersion;
import dev.worldmirror.toolkit.core.DimensionKey;
import dev.worldmirror.toolkit.core.WorldLayout;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The input stays closed and read-only, even when SQLite needs to rebuild shared memory. */
final class ClosedSave implements AutoCloseable {
    static final String DB = "DistantHorizons.sqlite";
    static final Set<String> DB_FILES = Set.of(DB, DB + "-wal", DB + "-shm", DB + "-journal");
    private record Stamp(long size, FileTime modified, Object key, boolean directory) {}

    final Path root;
    final WorldSaveVersion version;
    final WorldLayout layout;
    private final Map<Path, Stamp> snapshot;
    private final FileChannel lock;
    private final FileLock lease;

    ClosedSave(Path source) throws IOException {
        root = source.toAbsolutePath().normalize();
        if (!source.toRealPath().equals(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected an existing plain directory: " + source);
        var session = root.resolve("session.lock");
        if (Files.notExists(session, LinkOption.NOFOLLOW_LINKS)) {
            lock = null;
        } else {
            if (!Files.isRegularFile(session, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Expected a regular session.lock file");
            lock = FileChannel.open(session, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        }
        try {
            lease = lock == null ? null : lock.tryLock(0, Long.MAX_VALUE, true);
            if (lock != null && lease == null)
                throw new IOException("Close this world before inspecting it");
            snapshot = inventory();
            if (lock == null && snapshot.containsKey(Path.of("session.lock")))
                throw new IOException("Save was opened while inspecting it");
            version = WorldSaveVersion.read(root);
            layout = WorldLayout.forVersion(version.minecraftVersion());
        } catch (IOException | RuntimeException e) {
            close();
            if (e instanceof OverlappingFileLockException)
                throw new IOException("Save is in use", e);
            throw e;
        }
    }

    Path directory(String dimension) throws IOException {
        try {
            return layout.dimensionPath(root, new DimensionKey(dimension));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid dimension key: " + dimension, invalid);
        }
    }

    List<String> dimensions() throws IOException {
        var found = new java.util.TreeSet<String>();
        for (var key : List.of(DimensionKey.OVERWORLD, DimensionKey.NETHER, DimensionKey.END))
            found.add(key.value());
        for (Path file : snapshot.keySet()) {
            if (!file.startsWith("dimensions") || file.getNameCount() < 5
                    || !file.endsWith(Path.of("data", DB)))
                continue;
            String dimension = file.getName(1) + ":"
                    + file.subpath(2, file.getNameCount() - 2).toString().replace('\\', '/');
            if (directory(dimension).resolve("data").resolve(DB).equals(root.resolve(file)))
                found.add(dimension);
        }
        return List.copyOf(found);
    }

    void verify() throws IOException {
        if (lease != null && !lease.isValid())
            throw new IOException("Lost the save lock while reading");
        if (!snapshot.equals(inventory()))
            throw new IOException("Save changed while reading it, discard this result and retry");
    }

    private Map<Path, Stamp> inventory() throws IOException {
        Map<Path, Stamp> result = new HashMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (attrs.isOther() || attrs.isSymbolicLink())
                    throw new IOException("Unsupported directory link: " + dir);
                return record(dir, attrs);
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || attrs.isOther() || attrs.isSymbolicLink())
                    throw new IOException("Unsupported link or non-regular file: " + file);
                return record(file, attrs);
            }

            private FileVisitResult record(Path file, BasicFileAttributes attrs) {
                // Windows can refresh a directory's cached timestamp during the first walk.
                // The exact set of children is already covered by the inventory.
                result.put(root.relativize(file),
                        attrs.isDirectory()
                                ? new Stamp(0, null, attrs.fileKey(), true)
                                : new Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey(), false));
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }

    Path copyDatabase(Path source, Path privateDirectory) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Distant Horizons database is missing");
        Files.createDirectories(privateDirectory);
        for (String name : DB_FILES) {
            Path member = source.resolveSibling(name);
            if (snapshot.containsKey(root.relativize(member)))
                copy(member, privateDirectory.resolve(name));
        }
        verify();
        return privateDirectory.resolve(DB);
    }

    void copyWorld(Path destination, Set<Path> excluded) throws IOException {
        for (var entry : snapshot.entrySet()) {
            Path relative = entry.getKey();
            Path source = root.resolve(relative);
            if (relative.equals(Path.of("session.lock")) || excluded.contains(source))
                continue;
            Path target = destination.resolve(relative);
            if (entry.getValue().directory()) {
                Files.createDirectories(target);
            } else {
                Files.createDirectories(target.getParent());
                copy(source, target);
            }
        }
    }

    private static void copy(Path source, Path target) throws IOException {
        try (var input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(input, target);
        }
        if (Files.mismatch(source, target) != -1)
            throw new IOException("Copy verification failed for " + source);
    }

    static void discard(Path staging) throws IOException {
        Files.walkFileTree(staging, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null)
                    throw failure;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Override
    public void close() throws IOException {
        if (lock != null)
            lock.close();
    }
}
