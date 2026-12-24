package dev.nightmatica;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;

/** All user settings. Saved as config/nightmatica.json. */
public final class NmConfig {
    // Selection
    public String wandItem = "minecraft:stick";
    public boolean wandEnabled = true;
    public int wandRange = 512;
    public boolean renderSelection = true;
    public boolean renderLabels = true;
    public boolean renderFaces = true;
    public float labelScale = 1.0f;
    public int selectionColor = 0xFFB48CFF;
    public int placementColor = 0xFF6FD3FF;

    // Ghost blocks of the loaded schematic
    public boolean ghost = true;
    public int ghostRange = 16;
    public int layerMode = 0; // 0 everything, 1 one layer, 2 up to that layer
    public boolean ghostWrong = true;

    // Saving
    public boolean saveNightmatic = true;
    public boolean saveSchem = true;
    public boolean saveLitematic = false;
    public boolean includeEntities = true;
    public boolean includeBlockEntities = true;
    public boolean containerMemory = true;
    public boolean waitForChunks = true;
    public boolean autoTour = false;
    public boolean tourReturn = true;
    public int compression = 1; // 0 fast, 1 balanced, 2 small
    public String author = "";

    // Pasting
    /** The schematic replaces everything in its area, air included; the three filters below only count when this is off. */
    public boolean fullReplace = true;
    public boolean pasteAir = true;
    public boolean pasteEntities = true;
    public boolean pasteBlockEntities = true;
    public boolean skipIdentical = true;
    public int fluidMode = 0; // 0 all, 1 sources only, 2 none
    public int replaceMode = 0; // 0 everything, 1 only into air, 2 only non-air targets
    public int pasteMode = 0; // 0 auto, 1 direct (singleplayer), 2 commands, 3 commands + WorldEdit
    public int commandsPerTick = 15;
    public boolean chatFilter = true;
    public boolean pasteAutoTour = false;

    // Performance
    public int tickBudgetMs = 10;
    public int workerThreads = 0; // 0 = auto
    public boolean showHud = true;
    public boolean parallelWrites = true;
    public boolean notifyDone = true;

    // Interface
    public int accent = 0;
    public boolean particles = true;
    public int particleCount = 90;
    public boolean animations = true;
    public float animationSpeed = 1.0f;
    public boolean uiSounds = true;
    /** How strongly the glass bends what is behind it, how dark the world behind the menu gets, and 0 low / 1 medium / 2 high detail. */
    public float glassBend = 1.0f;
    public float glassDim = 0.28f;
    public int glassDetail = 2;
    public boolean rememberPage = true;
    public int lastPage = 0;
    public boolean gridView = true;
    public int sortMode = 0; // 0 newest, 1 name, 2 size
    public java.util.List<String> favorites = new java.util.ArrayList<>();
    public boolean confirmDelete = true;
    public boolean loadAtOriginal = true;

    // Audio
    public boolean music = true;
    public float musicVolume = 0.45f;
    public int musicTrack = -1; // -1 = alternate
    // Litematica tab
    public boolean litematicaSeen = false;
    public int upgradedTo = 0; // FileUpgrade.LEVEL once old files were upgraded
    // FAWE-Night server backend
    public boolean serverPaste = true;
    public boolean serverUploadAsk = false;
    public boolean keepLitematicaCopies = true;
    // extra effects
    public boolean cursorTrail = true;
    public boolean clickSparkles = true;
    public boolean constellations = true;
    public boolean starfield = true;
    // 3D preview
    public boolean preview3d = true;
    public boolean previewSpin = true;

    public int compressionLevel(boolean nightmatic) {
        return switch (compression) {
            case 0 -> 1;
            case 2 -> 9;
            default -> nightmatic ? 4 : 3;
        };
    }

    public int threads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return workerThreads > 0 ? workerThreads : Math.max(1, Math.min(12, cores - 2));
    }

    // ---------------------------------------------------------------------------------------------

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static NmConfig instance = new NmConfig();

    /** Server-thread time per slice while saving or pasting in singleplayer; slices only use the spare time between ticks. */
    public boolean writesAir() { return fullReplace || pasteAir; }

    public long worldSliceNs() { return Math.max(10, Math.min(40, tickBudgetMs * 2)) * 1_000_000L; }

    public static NmConfig get() { return instance; }

    private static Path file() { return Nightmatica.gameDir().resolve("config").resolve("nightmatica.json"); }

    public static void load() {
        try {
            Path f = file();
            if (Files.exists(f)) {
                NmConfig c = GSON.fromJson(Files.readString(f), NmConfig.class);
                if (c != null) instance = c;
            }
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not read nightmatica.json, using defaults", e);
        }
        instance.commandsPerTick = Math.max(1, Math.min(200, instance.commandsPerTick));
        instance.tickBudgetMs = Math.max(1, Math.min(40, instance.tickBudgetMs));
        instance.particleCount = Math.max(0, Math.min(250, instance.particleCount));
        instance.glassBend = Math.max(0f, Math.min(2f, instance.glassBend));
        instance.glassDim = Math.max(0f, Math.min(0.8f, instance.glassDim));
        instance.glassDetail = Math.max(0, Math.min(2, instance.glassDetail));
        instance.ghostRange = Math.max(4, Math.min(32, instance.ghostRange));
        instance.musicVolume = Math.max(0f, Math.min(1f, instance.musicVolume));
        if (instance.favorites == null) instance.favorites = new java.util.ArrayList<>();
        if (instance.wandItem == null || instance.wandItem.isBlank()) instance.wandItem = "minecraft:stick";
        if (instance.author == null) instance.author = "";
    }

    public static void save() {
        try {
            Path f = file();
            Files.createDirectories(f.getParent());
            Files.writeString(f, GSON.toJson(instance));
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not save nightmatica.json", e);
        }
    }
}
