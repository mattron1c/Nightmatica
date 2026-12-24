package dev.nightmatica.input;

import dev.nightmatica.NmConfig;
import dev.nightmatica.compat.MC;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

/**
 * Selection wand: left-click = position 1, right-click = position 2, at any distance up to the wand
 * range. The click is swallowed before the game sees it, so the wand never breaks or uses anything.
 */
public final class Wand {
    private Wand() {}

    public static boolean holding() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !NmConfig.get().wandEnabled) return false;
        ItemStack s = mc.player.getMainHandItem();
        return !s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(NmConfig.get().wandItem);
    }

    /** Runs before the game handles its own attack / use keys. */
    public static void tick(Minecraft mc) {
        if (mc.player == null || MC.screen() != null || !holding()) return;
        if (swallow(mc.options.keyAttack)) Keys.lookPos(true);
        if (swallow(mc.options.keyUse)) Keys.lookPos(false);
    }

    private static boolean swallow(KeyMapping k) {
        boolean clicked = false;
        while (k.consumeClick()) clicked = true;
        k.setDown(false);
        return clicked;
    }
}
