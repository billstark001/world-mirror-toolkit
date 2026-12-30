package dev.worldmirror.toolkit.dh;

import dev.worldmirror.toolkit.anvil.SaveInspection;
import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Count saved terrain slots, never assuming a region file contains 1,024 chunks. */
final class McaCoverage {
    private static final Pattern FILE = Pattern.compile("r\\.(0|-?[1-9]\\d*)\\.(0|-?[1-9]\\d*)\\.mca");
    private final Map<DhPosition, Long> counts = new HashMap<>();
    private final String problem;

    McaCoverage(Path region) {
        String failure = null;
        try {
            if (!Files.notExists(region))
                read(region);
        } catch (IOException | DirectoryIteratorException | ArithmeticException | NumberFormatException e) {
            failure = "Unverified MCA coverage: " + e.getMessage();
        }
        problem = failure;
    }

    private void read(Path region) throws IOException {
        try (var files = Files.newDirectoryStream(region, "*.mca")) {
            for (var path : files) {
                var match = FILE.matcher(path.getFileName().toString());
                if (!match.matches())
                    continue;
                int startX = Math.multiplyExact(Integer.parseInt(match.group(1)), 8);
                int startZ = Math.multiplyExact(Integer.parseInt(match.group(2)), 8);
                SaveInspection.occupiedSlots(path).stream().forEach(slot
                        -> counts.merge(new DhPosition(0, startX + slot % 32 / 4, startZ + slot / 128), 1L,
                                Long::sum));
            }
        }
        Map<DhPosition, Long> previous = counts;
        for (int level = 1; level <= 26; level++) {
            Map<DhPosition, Long> next = new HashMap<>();
            previous.forEach((p, count)
                                     -> next.merge(new DhPosition(p.detail() + 1, p.x() >> 1, p.z() >> 1),
                                             count, Long::sum));
            counts.putAll(next);
            previous = next;
        }
    }

    long slots(DhPosition position) {
        return problem == null ? counts.getOrDefault(position, 0L) : -1;
    }
    String problem() {
        return problem;
    }
}
