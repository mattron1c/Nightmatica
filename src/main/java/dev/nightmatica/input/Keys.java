package dev.nightmatica.input;

import dev.nightmatica.compat.MC;
import com.mojang.blaze3d.platform.InputConstants;
import dev.nightmatica.Actions;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.gui.NightScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
//#if MC >= 260100
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
//#else
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
//#endif

/** Keybinds (rebindable in Options → Controls → Nightmatica). */
public final class Keys {
    private Keys() {}

    public static KeyMapping menu, pos1, pos2, save, paste, undo, toggle, placeHere, ghost, layerUp, layerDown;

    //#if MC >= 12109
    private static KeyMapping.Category cat;
    //#else
    private static final String cat = "key.categories.nightmatica";
    //#endif

    public static void register() {
        //#if MC >= 12109
        cat = KeyMapping.Category.register(MC.id("main"));
        //#endif
        menu = key("menu", InputConstants.KEY_N);
        pos1 = key("pos1", InputConstants.UNKNOWN.getValue());
        pos2 = key("pos2", InputConstants.UNKNOWN.getValue());
        save = key("save", InputConstants.UNKNOWN.getValue());
        paste = key("paste", InputConstants.UNKNOWN.getValue());
        undo = key("undo", InputConstants.UNKNOWN.getValue());
        placeHere = key("place_here", InputConstants.UNKNOWN.getValue());
        toggle = key("toggle_render", InputConstants.UNKNOWN.getValue());
        ghost = key("ghost", InputConstants.UNKNOWN.getValue());
        layerUp = key("layer_up", InputConstants.UNKNOWN.getValue());
        layerDown = key("layer_down", InputConstants.UNKNOWN.getValue());
    }

    private static KeyMapping key(String id, int code) {
        KeyMapping k = new KeyMapping("key.nightmatica." + id, code, cat);
        //#if MC >= 260100
        return KeyMappingHelper.registerKeyMapping(k);
        //#else
        return KeyBindingHelper.registerKeyBinding(k);
        //#endif
    }

    public static void tick(Minecraft mc) {
        if (mc.player == null) return;
        while (menu.consumeClick()) if (!(MC.screen() instanceof NightScreen)) MC.setScreen(new NightScreen(null));
        while (pos1.consumeClick()) lookPos(true);
        while (pos2.consumeClick()) lookPos(false);
        while (save.consumeClick()) Actions.save(null, Actions.chosenFormats());
        while (paste.consumeClick()) Actions.paste(null);
        while (undo.consumeClick()) Actions.undo();
        while (placeHere.consumeClick()) {
            if (Actions.placement != null) {
                Actions.placement.origin = mc.player.blockPosition();
                Nightmatica.msg("Placement moved to your feet.");
            }
        }
        while (ghost.consumeClick()) toggleGhost();
        while (layerUp.consumeClick()) dev.nightmatica.render.Ghost.moveLayer(1);
        while (layerDown.consumeClick()) dev.nightmatica.render.Ghost.moveLayer(-1);
        while (toggle.consumeClick()) {
            NmConfig.get().renderSelection = !NmConfig.get().renderSelection;
            NmConfig.save();
        }
    }

    public static void toggleGhost() {
        NmConfig c = NmConfig.get();
        c.ghost = !c.ghost;
        NmConfig.save();
        Nightmatica.msg(c.ghost ? Actions.placement == null ? "Ghost blocks on. Load a schematic to see them." : "Ghost blocks on." : "Ghost blocks off.");
    }

    /** Long-range pick (default 512 blocks, loaded chunks only). */
    public static BlockPos crosshair() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return null;
        HitResult hr = mc.player.pick(NmConfig.get().wandRange, 1f, false);
        if (hr instanceof BlockHitResult bh && hr.getType() == HitResult.Type.BLOCK) return bh.getBlockPos();
        return null;
    }

    public static void lookPos(boolean first) {
        BlockPos p = crosshair();
        if (p == null) {
            Nightmatica.warn("No block under the crosshair within " + NmConfig.get().wandRange + " blocks.");
            return;
        }
        if (first) dev.nightmatica.selection.Selection.set1(p, true);
        else dev.nightmatica.selection.Selection.set2(p, true);
    }
}
