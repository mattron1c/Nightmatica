package dev.nightmatica;

import dev.nightmatica.capture.CaptureJob;
import dev.nightmatica.capture.ContainerMemory;
import dev.nightmatica.command.NmCommands;
import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.MC;
import dev.nightmatica.gui.Hud;
import dev.nightmatica.input.ChatFilter;
import dev.nightmatica.input.Keys;
import dev.nightmatica.input.Wand;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.render.WorldOverlay;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.InteractionResult;
//#if MC >= 12106
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
//#else
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
//#endif

/** Client entrypoint: wires every subsystem to Fabric API events. */
public final class NightmaticaClient implements ClientModInitializer {
    /** Scripted self-test; its class only exists in the development environment. */
    private static final boolean SMOKE = Boolean.getBoolean("nightmatica.smoke");

    private static Screen pending;

    /** Commands run from the chat screen, which closes right after; open the screen on the next tick instead. */
    public static void openLater(Screen s) { pending = s; }

    @Override
    public void onInitializeClient() {
        NmConfig.load();
        dev.nightmatica.gui.Theme.apply();
        Library.syncLitematica(true); // keep copies of Litematica's schematics (background thread)
        FileUpgrade.runIfNeeded();    // one-time: fix files saved by Nightmatica V1-V3
        dev.nightmatica.net.NightNet.register();
        Keys.register();
        NmCommands.register();
        WorldOverlay.register();
        ChatFilter.register();

        ClientTickEvents.START_CLIENT_TICK.register(Wand::tick);
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try {
                JobManager.tick();
                ContainerMemory.tick();
                dev.nightmatica.gui.MenuMusic.tick();
                Keys.tick(mc);
                dev.nightmatica.render.Ghost.tick();
                WorldOverlay.tick();
            } catch (Throwable t) {
                Nightmatica.LOG.error("Nightmatica tick failed", t);
            }
            if (pending != null && mc.player != null) {
                Screen s = pending;
                pending = null;
                MC.setScreen(s);
            }
            if (SMOKE) dev.nightmatica.dev.SmokeTest.tick(mc);
        });
        //#if MC >= 12106
        HudElementRegistry.addLast(MC.id("hud"), (g, dt) -> Hud.render(new Gfx(g)));
        //#else
        HudRenderCallback.EVENT.register((g, dt) -> Hud.render(new Gfx(g)));
        //#endif
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (level.isClientSide()) ContainerMemory.onUseBlock(hit.getBlockPos());
            return InteractionResult.PASS;
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> mc.execute(() -> {
            for (Job j : JobManager.active()) {
                if (j instanceof PasteJob) j.cancel();
                else if (j instanceof CaptureJob cj) cj.disconnected();
            }
            ContainerMemory.save();
            dev.nightmatica.paste.UndoStack.clear();
            dev.nightmatica.paste.VerifyJob.last = null;
            pending = null;
        }));
        Nightmatica.LOG.info("Nightmatica {} ready on Minecraft {}", Nightmatica.VERSION, MC.version());
    }
}
