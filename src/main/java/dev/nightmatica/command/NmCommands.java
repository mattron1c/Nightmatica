package dev.nightmatica.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import dev.nightmatica.Actions;
import dev.nightmatica.Library;
import dev.nightmatica.NightmaticaClient;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.capture.CaptureJob;
import dev.nightmatica.capture.ContainerMemory;
import dev.nightmatica.gui.NightScreen;
import dev.nightmatica.io.Formats;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.NmConfig;
import dev.nightmatica.selection.Areas;
import dev.nightmatica.selection.Selection;
import dev.nightmatica.util.Cmd;
import dev.nightmatica.util.Fmt;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import java.nio.file.Path;
import java.util.List;


/** /nightmatica (alias /nm) - client-side commands. */
public final class NmCommands {
    private NmCommands() {}

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> {
            dispatcher.register(build("nightmatica"));
            dispatcher.register(build("nm"));
        });
    }

    private static int ok(Runnable r) {
        r.run();
        return 1;
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> literal(String s) { return LiteralArgumentBuilder.literal(s); }
    private static <T> RequiredArgumentBuilder<FabricClientCommandSource, T> argument(String s, ArgumentType<T> t) { return RequiredArgumentBuilder.argument(s, t); }

    private static LiteralArgumentBuilder<FabricClientCommandSource> build(String root) {
        return literal(root)
                .executes(c -> ok(() -> NightmaticaClient.openLater(new NightScreen(null))))
                .then(literal("menu").executes(c -> ok(() -> NightmaticaClient.openLater(new NightScreen(null)))))
                .then(literal("help").executes(c -> ok(NmCommands::help)))
                .then(posCommand("pos1", true))
                .then(posCommand("pos2", false))
                .then(literal("hpos1").executes(c -> ok(() -> dev.nightmatica.input.Keys.lookPos(true))))
                .then(literal("hpos2").executes(c -> ok(() -> dev.nightmatica.input.Keys.lookPos(false))))
                .then(literal("sel")
                        .executes(c -> ok(NmCommands::selInfo))
                        .then(literal("info").executes(c -> ok(NmCommands::selInfo)))
                        .then(literal("clear").executes(c -> ok(() -> { Selection.clear(); Nightmatica.msg("Selection cleared."); })))
                        .then(literal("fullheight").executes(c -> ok(() -> { Selection.fullHeight(); selInfo(); })))
                        .then(literal("chunks").executes(c -> ok(() -> { Selection.snapChunks(); selInfo(); })))
                        .then(sizeCommand("expand", 1))
                        .then(sizeCommand("contract", -1))
                        .then(literal("shift").then(argument("amount", IntegerArgumentType.integer())
                                .executes(c -> ok(() -> { Selection.shift(lookDir(), IntegerArgumentType.getInteger(c, "amount")); selInfo(); }))
                                .then(argument("dir", StringArgumentType.word()).suggests((c, b) -> suggest(b, DIRS))
                                        .executes(c -> ok(() -> { Selection.shift(dir(c), IntegerArgumentType.getInteger(c, "amount")); selInfo(); }))))))
                .then(literal("save")
                        .executes(c -> ok(() -> Actions.save(null, Actions.chosenFormats())))
                        .then(argument("name", StringArgumentType.string())
                                .executes(c -> ok(() -> Actions.save(StringArgumentType.getString(c, "name"), Actions.chosenFormats())))
                                .then(argument("format", StringArgumentType.word()).suggests((c, b) -> suggest(b, List.of("nightmatic", "schem", "litematic", "all")))
                                        .executes(c -> ok(() -> Actions.save(StringArgumentType.getString(c, "name"), formats(StringArgumentType.getString(c, "format"))))))))
                .then(literal("finish").executes(c -> ok(() -> {
                    Job j = Actions.captureRunning();
                    if (j instanceof CaptureJob cj) { cj.finishNow(); Nightmatica.msg("Saving now; chunks that never loaded become air."); }
                    else Nightmatica.bad("No save is waiting for chunks.");
                })))
                .then(literal("load").then(fileArg()
                        .executes(c -> ok(() -> Actions.load(file(c), true)))
                        .then(literal("here").executes(c -> ok(() -> Actions.load(file(c), false))))
                        .then(literal("original").executes(c -> ok(() -> Actions.load(file(c), true))))))
                .then(literal("unload").executes(c -> ok(() -> { Actions.unload(); Nightmatica.msg("Placement removed."); })))
                .then(literal("ghost").executes(c -> ok(dev.nightmatica.input.Keys::toggleGhost)))
                .then(literal("layer")
                        .then(literal("all").executes(c -> ok(() -> { NmConfig.get().layerMode = 0; NmConfig.save(); dev.nightmatica.render.Ghost.restart(); Nightmatica.msg("Showing every layer."); })))
                        .then(literal("up").executes(c -> ok(() -> dev.nightmatica.render.Ghost.moveLayer(1))))
                        .then(literal("down").executes(c -> ok(() -> dev.nightmatica.render.Ghost.moveLayer(-1))))
                        .then(argument("number", IntegerArgumentType.integer(1)).executes(c -> ok(() -> withPlacement(p -> {
                            NmConfig cfg = NmConfig.get();
                            if (cfg.layerMode == 0) cfg.layerMode = 1;
                            NmConfig.save();
                            dev.nightmatica.render.Ghost.layer = Math.min(p.sizeY(), IntegerArgumentType.getInteger(c, "number")) - 1;
                            dev.nightmatica.render.Ghost.restart();
                        })))))
                .then(literal("area")
                        .then(literal("save").then(argument("name", StringArgumentType.greedyString()).executes(c -> ok(() -> Areas.save(StringArgumentType.getString(c, "name"))))))
                        .then(literal("load").then(areaArg().executes(c -> ok(() -> withArea(c, Areas::select)))))
                        .then(literal("delete").then(areaArg().executes(c -> ok(() -> withArea(c, a -> { Areas.delete(a); Nightmatica.msg("Area \"" + a.name + "\" removed."); }))))))
                .then(literal("place")
                        .then(literal("here").executes(c -> ok(() -> withPlacement(p -> p.origin = Minecraft.getInstance().player.blockPosition()))))
                        .then(literal("original").executes(c -> ok(() -> withPlacement(p -> {
                            if (p.clip.meta.hasOrigin) p.origin = new BlockPos(p.clip.meta.originX, p.clip.meta.originY, p.clip.meta.originZ);
                            else Nightmatica.bad("This schematic has no saved position.");
                        }))))
                        .then(literal("move").then(argument("dx", IntegerArgumentType.integer()).then(argument("dy", IntegerArgumentType.integer()).then(argument("dz", IntegerArgumentType.integer())
                                .executes(c -> ok(() -> withPlacement(p -> p.origin = p.origin.offset(IntegerArgumentType.getInteger(c, "dx"), IntegerArgumentType.getInteger(c, "dy"), IntegerArgumentType.getInteger(c, "dz"))))))))))
                .then(literal("rotate")
                        .executes(c -> ok(() -> withPlacement(p -> p.rotate(Rotation.CLOCKWISE_90))))
                        .then(literal("cw").executes(c -> ok(() -> withPlacement(p -> p.rotate(Rotation.CLOCKWISE_90)))))
                        .then(literal("ccw").executes(c -> ok(() -> withPlacement(p -> p.rotate(Rotation.COUNTERCLOCKWISE_90)))))
                        .then(literal("180").executes(c -> ok(() -> withPlacement(p -> p.rotate(Rotation.CLOCKWISE_180))))))
                .then(literal("mirror")
                        .then(literal("x").executes(c -> ok(() -> withPlacement(p -> p.toggleMirror(Mirror.FRONT_BACK)))))
                        .then(literal("z").executes(c -> ok(() -> withPlacement(p -> p.toggleMirror(Mirror.LEFT_RIGHT))))))
                .then(literal("paste")
                        .executes(c -> ok(() -> Actions.paste(null)))
                        .then(literal("direct").executes(c -> ok(() -> Actions.paste(PasteJob.Mode.DIRECT))))
                        .then(literal("commands").executes(c -> ok(() -> Actions.paste(PasteJob.Mode.COMMANDS))))
                        .then(literal("worldedit").executes(c -> ok(() -> Actions.paste(PasteJob.Mode.WORLDEDIT)))))
                .then(literal("undo").executes(c -> ok(Actions::undo)))
                .then(literal("cancel").executes(c -> ok(() -> {
                    int n = JobManager.active().size();
                    JobManager.cancelAll();
                    Nightmatica.msg(n == 0 ? "Nothing is running." : "Cancelled " + n + " job(s).");
                })))
                .then(literal("jobs").executes(c -> ok(NmCommands::jobs)))
                .then(literal("list").executes(c -> ok(NmCommands::list)))
                .then(literal("convert").then(fileArg().then(argument("format", StringArgumentType.word()).suggests((c, b) -> suggest(b, List.of("nightmatic", "schem", "litematic")))
                        .executes(c -> ok(() -> {
                            Formats.Format f = Formats.Format.byId(StringArgumentType.getString(c, "format"));
                            if (f == null) Nightmatica.bad("Format must be nightmatic, schem or litematic.");
                            else Actions.convert(file(c), f);
                        })))))
                .then(literal("import").then(literal("litematica")
                        .executes(c -> ok(() -> Actions.convertAll(Library.Source.LITEMATICA, Formats.Format.NIGHTMATIC)))
                        .then(argument("format", StringArgumentType.word()).suggests((c, b) -> suggest(b, List.of("nightmatic", "schem")))
                                .executes(c -> ok(() -> {
                                    Formats.Format f = Formats.Format.byId(StringArgumentType.getString(c, "format"));
                                    Actions.convertAll(Library.Source.LITEMATICA, f == null ? Formats.Format.NIGHTMATIC : f);
                                })))))
                .then(literal("folder").executes(c -> ok(() -> Actions.openFolder(Nightmatica.schematicsDir()))))
                .then(literal("memory")
                        .executes(c -> ok(() -> Nightmatica.msg("Container Memory knows " + ContainerMemory.size() + " containers on this server.")))
                        .then(literal("clear").executes(c -> ok(() -> { ContainerMemory.clear(); Nightmatica.msg("Container Memory cleared."); }))))
                .then(literal("status").executes(c -> ok(NmCommands::status)));
    }

    // ---- helpers ----

    private static final List<String> DIRS = List.of("up", "down", "north", "south", "east", "west", "look", "vert", "all");

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<FabricClientCommandSource, String> fileArg() {
        return argument("file", StringArgumentType.string()).suggests((c, b) -> {
            String rem = b.getRemaining().toLowerCase();
            for (String s : Library.completions()) {
                // unquoted brigadier strings only allow 0-9 A-Z a-z _ - . + ; anything else (/, spaces...) must be quoted
                String q = StringReaderOk(s) ? s : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
                if (q.toLowerCase().startsWith(rem) || s.toLowerCase().startsWith(rem.replace("\"", ""))) b.suggest(q);
            }
            return b.buildFuture();
        });
    }

    private static RequiredArgumentBuilder<FabricClientCommandSource, String> areaArg() {
        return argument("name", StringArgumentType.greedyString()).suggests((c, b) -> suggest(b, Areas.here().stream().map(a -> a.name).toList()));
    }

    private static void withArea(CommandContext<FabricClientCommandSource> c, java.util.function.Consumer<Areas.Area> then) {
        String n = StringArgumentType.getString(c, "name");
        Areas.Area a = Areas.find(n);
        if (a == null) Nightmatica.bad("No area called \"" + n + "\" in this world.");
        else then.accept(a);
    }

    private static boolean StringReaderOk(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (!com.mojang.brigadier.StringReader.isAllowedInUnquotedString(s.charAt(i))) return false;
        return true;
    }

    private static Path file(CommandContext<FabricClientCommandSource> c) {
        String s = StringArgumentType.getString(c, "file");
        Path p = Library.resolve(s);
        if (p == null) Nightmatica.bad("No schematic called \"" + s + "\". /nightmatica list shows what you have.");
        return p;
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggest(
            com.mojang.brigadier.suggestion.SuggestionsBuilder b, List<String> opts) {
        String rem = b.getRemaining().toLowerCase();
        for (String o : opts) if (o.toLowerCase().startsWith(rem)) b.suggest(o);
        return b.buildFuture();
    }

    private static List<Formats.Format> formats(String s) {
        if (s.equalsIgnoreCase("all")) return List.of(Formats.Format.NIGHTMATIC, Formats.Format.SCHEM, Formats.Format.LITEMATIC);
        Formats.Format f = Formats.Format.byId(s);
        return f == null ? Actions.chosenFormats() : List.of(f);
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> posCommand(String name, boolean first) {
        return literal(name)
                .executes(c -> ok(() -> setPos(first, Minecraft.getInstance().player.blockPosition())))
                .then(literal("look").executes(c -> ok(() -> dev.nightmatica.input.Keys.lookPos(first))))
                .then(argument("x", IntegerArgumentType.integer()).then(argument("y", IntegerArgumentType.integer()).then(argument("z", IntegerArgumentType.integer())
                        .executes(c -> ok(() -> setPos(first, new BlockPos(IntegerArgumentType.getInteger(c, "x"), IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z"))))))));
    }

    private static void setPos(boolean first, BlockPos p) {
        if (first) Selection.set1(p, true);
        else Selection.set2(p, true);
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> sizeCommand(String name, int sign) {
        return literal(name).then(argument("amount", IntegerArgumentType.integer(1))
                .executes(c -> ok(() -> { resize(lookDir(), sign * IntegerArgumentType.getInteger(c, "amount")); selInfo(); }))
                .then(argument("dir", StringArgumentType.word()).suggests((c, b) -> suggest(b, DIRS))
                        .executes(c -> ok(() -> {
                            String d = StringArgumentType.getString(c, "dir").toLowerCase();
                            int n = sign * IntegerArgumentType.getInteger(c, "amount");
                            if (d.equals("vert")) { resize(Direction.UP, n); resize(Direction.DOWN, n); }
                            else if (d.equals("all")) for (Direction dd : Direction.values()) resize(dd, n);
                            else resize(dir(c), n);
                            selInfo();
                        }))));
    }

    private static void resize(Direction d, int n) {
        // "contract east 5" pulls the east face in, like WorldEdit.
        Selection.expand(d, n);
    }

    private static Direction lookDir() {
        var p = Minecraft.getInstance().player;
        if (p == null) return Direction.NORTH;
        if (p.getXRot() < -60) return Direction.UP;
        if (p.getXRot() > 60) return Direction.DOWN;
        return p.getDirection();
    }

    private static Direction dir(CommandContext<FabricClientCommandSource> c) {
        String s = StringArgumentType.getString(c, "dir").toLowerCase();
        if (s.equals("look")) return lookDir();
        Direction d = Direction.byName(s);
        return d == null ? lookDir() : d;
    }

    private static void withPlacement(java.util.function.Consumer<dev.nightmatica.paste.Placement> f) {
        var p = Actions.placement;
        if (p == null) { Nightmatica.bad("Nothing loaded. /nightmatica load <name>"); return; }
        f.accept(p);
        BlockPos o = p.origin;
        Nightmatica.msg("Placement at " + o.getX() + ", " + o.getY() + ", " + o.getZ() + " (" + Fmt.dims(p.sizeX(), p.sizeY(), p.sizeZ()) + ")");
    }

    private static void selInfo() {
        if (!Selection.complete()) {
            Nightmatica.msg("Selection: pos1 " + fmt(Selection.pos1) + ", pos2 " + fmt(Selection.pos2));
            return;
        }
        BlockPos a = Selection.min(), b = Selection.max();
        Nightmatica.msg("Selection " + fmt(a) + " → " + fmt(b) + " = " + Fmt.dims(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ())
                + " (" + Fmt.num(Selection.volume()) + " blocks, " + Fmt.num(Selection.chunkCount()) + " chunks)");
    }

    private static String fmt(BlockPos p) { return p == null ? "unset" : p.getX() + ", " + p.getY() + ", " + p.getZ(); }

    private static void jobs() {
        var l = JobManager.all();
        if (l.isEmpty()) { Nightmatica.msg("No jobs yet."); return; }
        for (Job j : l.subList(0, Math.min(8, l.size()))) {
            String s = j.title + " - " + (j.finished() ? j.result() : j.stage() + " " + Math.round(j.fraction() * 100) + "% " + j.detail());
            Nightmatica.msg(s, j.finished() ? Nightmatica.MUTED : Nightmatica.TEXT);
        }
    }

    private static void list() {
        var l = Library.scan(Library.Source.NIGHTMATICA);
        if (l.isEmpty()) { Nightmatica.msg("No schematics yet. Select an area and /nightmatica save <name>."); return; }
        Nightmatica.msg(l.size() + " schematic(s) in " + Nightmatica.schematicsDir() + ":");
        for (var e : l.subList(0, Math.min(15, l.size())))
            Nightmatica.msg("  " + (e.folder().isEmpty() ? "" : e.folder() + "/") + e.name() + e.format().ext + "  " + Fmt.bytes(e.size()) + "  " + Fmt.date(e.modified()), Nightmatica.MUTED);
        var lit = Library.scan(Library.Source.LITEMATICA);
        if (!lit.isEmpty()) Nightmatica.msg(lit.size() + " Litematica file(s) found - /nightmatica import litematica converts them all.", Nightmatica.ACCENT2);
    }

    private static void status() {
        Minecraft mc = Minecraft.getInstance();
        boolean sp = mc.getSingleplayerServer() != null;
        Nightmatica.msg("Nightmatica " + Nightmatica.VERSION + " · " + (sp ? "singleplayer (direct world access)" : "server"));
        Nightmatica.msg("OP: " + (Cmd.isOp() ? "yes" : "no") + " · WorldEdit on server: " + (Cmd.worldEdit() ? (Cmd.fawe() ? "FAWE" : "yes") : "no")
                + " · paste mode now: " + PasteJob.autoMode(), Nightmatica.MUTED);
        Nightmatica.msg("Workers: " + dev.nightmatica.NmConfig.get().threads() + " · max memory " + Fmt.bytes(Runtime.getRuntime().maxMemory())
                + " · Container Memory: " + ContainerMemory.size(), Nightmatica.MUTED);
    }

    private static void help() {
        String[] lines = {
                "/nm  - open the menu (also key N)",
                "/nm pos1|pos2 [x y z | look]  - set a corner (wand: stick, left/right click at any range)",
                "/nm sel [info|clear|fullheight|chunks|expand|contract|shift]",
                "/nm save [name] [nightmatic|schem|litematic|all]  - save the selection",
                "/nm finish  - save now even if some chunks never loaded",
                "/nm load <file> [here|original] · /nm unload",
                "/nm place here|original|move dx dy dz · /nm rotate [cw|ccw|180] · /nm mirror x|z",
                "/nm paste [direct|commands|worldedit] · /nm undo · /nm cancel · /nm jobs",
                "/nm convert <file> <format> · /nm import litematica [format] · /nm list · /nm folder",
                "/nm memory [clear] · /nm status"
        };
        Nightmatica.msg("Commands:", Nightmatica.ACCENT);
        for (String l : lines) Nightmatica.msg(l, Nightmatica.MUTED);
    }

}
