package dev.worldmirror.toolkit.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class IsolatedOutputTest {
    @TempDir Path temp;

    @Test
    void acceptsANewSiblingAndChecksEveryInput() throws IOException {
        var save = Files.createDirectory(temp.resolve("mirror"));
        var export = Files.createDirectories(temp.resolve("review/export"));
        var nested = Files.createDirectory(export.resolve("evidence"));
        var output = temp.resolve("new");
        assertEquals(output, IsolatedOutput.requireNew(output, save, null, export));
        assertFalse(Files.exists(output));
        assertThrows(
                IOException.class, () -> IsolatedOutput.requireNew(nested.resolve("copy"), save, export));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(save.resolve("copy"), save, export));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(export, save));
        assertThrows(
                IOException.class, () -> IsolatedOutput.requireNew(output.resolve("missing-parent"), save));
    }

    @Test
    void detectsGameDirectoriesEvenWhenTheyAreNotInputEvidence() throws IOException {
        for (String name : new String[] {"saves", "DOWNLOADED_WORLDS"}) {
            var nested = Files.createDirectories(temp.resolve(name).resolve("nested"));
            assertThrows(IOException.class, () -> IsolatedOutput.requireNew(nested.resolve("new")));
        }
        var detached = Files.createDirectories(temp.resolve("standalone/backups"));
        Files.createFile(detached.getParent().resolve("level.dat"));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(detached.resolve("new")));
    }

    @Test
    void requiresARealParentAndANewDirectoryName() throws IOException {
        var file = Files.createFile(temp.resolve("file"));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(file.resolve("new")));
        assertThrows(IOException.class, () -> IsolatedOutput.requireNew(temp.resolve("new/.")));
        assertFalse(Files.exists(temp.resolve("new")));
    }
}
