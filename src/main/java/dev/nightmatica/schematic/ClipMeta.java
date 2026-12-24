package dev.nightmatica.schematic;

/** Descriptive data carried by every format that can hold it. */
public final class ClipMeta {
    public String name = "Untitled";
    public String author = "";
    public String description = "";
    public long created = System.currentTimeMillis();
    public long modified = created;
    public int dataVersion;
    public String dimension = "";
    /** World position of the region's minimum corner when it was captured (for "paste at original position"). */
    public boolean hasOrigin;
    public int originX, originY, originZ;
    public String sourceFormat = "nightmatic";
    /** Top-down preview, ARGB. Null if not computed. */
    public int[] preview;
    public int previewW, previewH;
    public long nonAir = -1;
    /** Blocks that were in chunks that never loaded during capture (saved as air). */
    public long missingSections;

    public ClipMeta copy() {
        ClipMeta m = new ClipMeta();
        m.name = name; m.author = author; m.description = description; m.created = created; m.modified = modified;
        m.dataVersion = dataVersion; m.dimension = dimension; m.hasOrigin = hasOrigin;
        m.originX = originX; m.originY = originY; m.originZ = originZ; m.sourceFormat = sourceFormat;
        m.preview = preview; m.previewW = previewW; m.previewH = previewH; m.nonAir = nonAir; m.missingSections = missingSections;
        return m;
    }
}
