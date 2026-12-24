package dev.nightmatica.compat;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;

import java.util.function.Consumer;

/** The few Minecraft calls whose names differ between 1.21.1 and 26.3. */
public final class MC {
    private MC() {}

    public static Identifier id(String path) { return Identifier.fromNamespaceAndPath("nightmatica", path); }

    public static String dim(Level l) {
        //#if MC >= 12111
        return l.dimension().identifier().toString();
        //#else
        return l.dimension().location().toString();
        //#endif
    }

    /** Lowest block Y. */
    public static int minY(Level l) {
        //#if MC >= 12102
        return l.getMinY();
        //#else
        return l.getMinBuildHeight();
        //#endif
    }

    /** Highest block Y (inclusive). */
    public static int maxY(Level l) {
        //#if MC >= 12102
        return l.getMaxY();
        //#else
        return l.getMaxBuildHeight() - 1;
        //#endif
    }

    public static int chunkX(ChunkPos p) {
        //#if MC >= 260100
        return p.x();
        //#else
        return p.x;
        //#endif
    }

    public static int chunkZ(ChunkPos p) {
        //#if MC >= 260100
        return p.z();
        //#else
        return p.z;
        //#endif
    }

    /** x in the low half, z in the high half (same packing Minecraft uses). */
    public static long chunkKey(int x, int z) { return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32); }

    public static void markUnsaved(ChunkAccess c) {
        //#if MC >= 12102
        c.markUnsaved();
        //#else
        c.setUnsaved(true);
        //#endif
    }

    public static Screen screen() {
        //#if MC >= 260200
        return Minecraft.getInstance().gui.screen();
        //#else
        return Minecraft.getInstance().screen;
        //#endif
    }

    public static void setScreen(Screen s) {
        //#if MC >= 260200
        Minecraft.getInstance().gui.setScreen(s);
        //#else
        Minecraft.getInstance().setScreen(s);
        //#endif
    }

    public static boolean hideGui() {
        //#if MC >= 260200
        return Minecraft.getInstance().gui.hud.isHidden();
        //#else
        return Minecraft.getInstance().options.hideGui;
        //#endif
    }

    public static boolean isOp() {
        var p = Minecraft.getInstance().player;
        if (p == null) return false;
        //#if MC >= 12111
        return p.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        //#else
        return p.hasPermissions(2);
        //#endif
    }

    public static void chat(Component c) {
        var p = Minecraft.getInstance().player;
        if (p == null) return;
        //#if MC >= 260100
        p.sendSystemMessage(c);
        //#else
        p.displayClientMessage(c, false);
        //#endif
    }

    /** Minecraft's mouse button number -> 0 left, 1 right, 2 middle (26.3 numbers them 1, 3, 2). */
    public static int button(int b) {
        //#if MC >= 260300
        return b == 1 ? 0 : b == 3 ? 1 : b;
        //#else
        return b;
        //#endif
    }

    /** The reverse of {@link #button}. */
    public static int rawButton(int b) {
        //#if MC >= 260300
        return b == 0 ? 1 : b == 1 ? 3 : b;
        //#else
        return b;
        //#endif
    }

    public static void openPath(java.nio.file.Path p) {
        //#if MC >= 260300
        com.mojang.blaze3d.Blaze3D.openPath(p);
        //#elseif MC >= 12111
        net.minecraft.util.Util.getPlatform().openPath(p);
        //#else
        net.minecraft.Util.getPlatform().openPath(p);
        //#endif
    }

    /** Block lookup for the state parser. */
    public static net.minecraft.core.HolderLookup<net.minecraft.world.level.block.Block> blocks() {
        //#if MC >= 12102
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK;
        //#else
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.asLookup();
        //#endif
    }

    public static int dataVersion() {
        //#if MC >= 12106
        return SharedConstants.getCurrentVersion().dataVersion().version();
        //#else
        return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        //#endif
    }

    public static String version() {
        //#if MC >= 12106
        return SharedConstants.getCurrentVersion().name();
        //#else
        return SharedConstants.getCurrentVersion().getName();
        //#endif
    }

    /** Volume slider the menu music follows. */
    public static SoundSource uiSound() {
        //#if MC >= 12106
        return SoundSource.UI;
        //#else
        return SoundSource.MASTER;
        //#endif
    }

    /** "strict" (no block updates) only exists for /fill and /setblock since 1.21.5. */
    public static String strict() {
        //#if MC >= 12105
        return " strict";
        //#else
        return "";
        //#endif
    }

    public static RenderTarget target() {
        Minecraft mc = Minecraft.getInstance();
        //#if MC >= 260200
        return mc.gameRenderer.mainRenderTarget();
        //#else
        return mc.getMainRenderTarget();
        //#endif
    }

    /** Hands over the current frame as 0xRRGGBB pixels; may arrive a few frames later, always on the render thread. */
    public static void capture(CaptureSink sink) {
        try {
            Consumer<NativeImage> c = img -> {
                try (img) {
                    int w = img.getWidth(), h = img.getHeight();
                    int[] px = new int[w * h];
                    //#if MC >= 12104
                    int[] a = img.getPixels();
                    for (int i = 0; i < px.length; i++) px[i] = a[i] & 0xFFFFFF;
                    //#elseif MC >= 12102
                    for (int y = 0, i = 0; y < h; y++) for (int x = 0; x < w; x++) px[i++] = img.getPixel(x, y) & 0xFFFFFF;
                    //#else
                    for (int y = 0, i = 0; y < h; y++) for (int x = 0; x < w; x++) { int p = img.getPixelRGBA(x, y); px[i++] = (p & 255) << 16 | p & 0xFF00 | p >> 16 & 255; }
                    //#endif
                    sink.accept(px, w, h);
                }
            };
            //#if MC >= 12105
            Screenshot.takeScreenshot(target(), c);
            //#else
            c.accept(Screenshot.takeScreenshot(target()));
            //#endif
        } catch (Throwable t) {
            dev.nightmatica.Nightmatica.LOG.warn("Could not photograph the world for the menu background", t);
        }
    }

    public interface CaptureSink { void accept(int[] rgb, int w, int h); }
}
