package dev.nightmatica.input;

import dev.nightmatica.NmConfig;
import dev.nightmatica.paste.PasteJob;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.Locale;

/** Hides the flood of "Successfully filled..." / WorldEdit feedback while a command paste is running. */
public final class ChatFilter {
    private ChatFilter() {}

    public static long hidden;

    private static final String[] KEYS = {"commands.fill.", "commands.setblock.", "commands.summon.", "commands.kill.", "commands.teleport.", "argument.pos."};
    private static final String[] TEXT = {"position set", "operation completed", "have been changed", "blocks changed", "block(s) have been",
            "operation took", "teleported"};

    public static void register() {
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> !shouldHide(message));
    }

    private static boolean shouldHide(Component c) {
        if (!NmConfig.get().chatFilter) return false;
        if (!PasteJob.commandPasteRunning() && !dev.nightmatica.Actions.tourRunning()) return false;
        if (c.getContents() instanceof TranslatableContents tc) {
            for (String k : KEYS) if (tc.getKey().startsWith(k)) { hidden++; return true; }
        }
        String s = c.getString().toLowerCase(Locale.ROOT);
        for (String t : TEXT) if (s.contains(t)) { hidden++; return true; }
        return false;
    }
}
