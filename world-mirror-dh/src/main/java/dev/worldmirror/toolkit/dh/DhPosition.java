package dev.worldmirror.toolkit.dh;

/** FullData key, using database detail levels rather than internal section levels. */
public record DhPosition(int detail, int x, int z) implements Comparable<DhPosition> {
    public DhPosition {
        if (detail < 0 || detail > 26)
            throw new IllegalArgumentException("DetailLevel must be between 0 and 26");
    }

    public static DhPosition parse(String text) {
        String[] tokens = text.split(",", -1);
        if (tokens.length != 3)
            throw new IllegalArgumentException("Expected detail,x,z");
        return new DhPosition(
                Integer.parseInt(tokens[0]), Integer.parseInt(tokens[1]), Integer.parseInt(tokens[2]));
    }

    public long chunksPerSide() {
        return 4L << detail;
    }

    @Override
    public int compareTo(DhPosition other) {
        int cmp = Integer.compare(detail, other.detail);
        if (cmp == 0)
            cmp = Integer.compare(x, other.x);
        return cmp == 0 ? Integer.compare(z, other.z) : cmp;
    }
}
