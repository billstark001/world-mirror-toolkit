package dev.worldmirror.toolkit.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.worldmirror.toolkit.anvil.ReplayRepair;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "repair-replay", mixinStandardHelpOptions = true,
        description =
                "Preview historical Nether replay gaps and optionally publish a separate repaired copy.")
public final class RepairReplayCommand implements Callable<Integer> {
    @Option(names = "--save", required = true, description = "Offline World Mirror save") Path save;
    @Option(names = "--export", description = "New export-analysis world from the original replay")
    Path export;
    @Option(names = "--backup", description = "Earlier, unpacked mirror backup with its index") Path backup;
    @Option(names = "--bounds", split = ",", description = "Inclusive chunk minX,minZ,maxX,maxZ")
    int[] bounds;
    @Option(names = "--infer-from-below",
            description = "Allow estimated plains-only air layers without source evidence")
    boolean infer;
    @Option(names = "--out", description = "New directory outside the source and game save folders") Path out;
    @Option(names = "--apply", description = "Fingerprint printed by the identical preview") String approval;

    @Override
    public Integer call() throws Exception {
        if ((approval == null) != (out == null))
            throw new IllegalArgumentException("Supply both --out and --apply, or neither for preview");
        if (bounds != null && bounds.length != 4)
            throw new IllegalArgumentException("--bounds needs four coordinates");
        var area =
                bounds == null ? null : new ReplayRepair.Bounds(bounds[0], bounds[1], bounds[2], bounds[3]);
        var repair = new ReplayRepair();
        var plan = repair.plan(new ReplayRepair.Options(save, export, backup, area, infer));
        var summary = plan.summary();
        if (approval != null) {
            if (!approval.equals(plan.fingerprint()))
                throw new IllegalArgumentException("Preview changed. Review a new plan.");
            summary.put("output", repair.execute(plan, out).toString());
        }
        System.out.println(new ObjectMapper().writeValueAsString(summary));
        return 0;
    }
}
