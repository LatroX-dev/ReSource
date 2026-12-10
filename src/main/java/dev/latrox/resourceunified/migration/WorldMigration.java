package dev.latrox.resourceunified.migration;

import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.migration.ui.MigrationUi;
import dev.latrox.resourceunified.migration.ui.MigrationUiText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;

/** A migration request belongs to one open world. It runs only after Minecraft closes its writers. */
public final class WorldMigration {
    private static final Logger LOG = LogUtils.getLogger();
    private record Request(Path world, WorldMappings mapping, boolean remove, ProviderRetirement retirement) {}
    private static final Map<MinecraftServer, Request> REQUESTS = new ConcurrentHashMap<>();
    private static final Set<MinecraftServer> PREVIEWS = ConcurrentHashMap.newKeySet();
    private WorldMigration() {}

    public static void register(IEventBus modBus) {
        MigrationUi.register(modBus);
        modBus.addListener(ProviderRetirement::addProfilePack);
        NeoForge.EVENT_BUS.addListener(WorldMigration::commands);
        NeoForge.EVENT_BUS.addListener(WorldMigration::beforeStart);
        NeoForge.EVENT_BUS.addListener(WorldMigration::afterStop);
    }

    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal(ReSource.ID).then(
            Commands.literal("migrate").requires(WorldMigration::canManage)
                .then(MigrationUi.uiCommand())
                .then(Commands.literal("preview").executes(c -> preview(c.getSource()))
                    .then(Commands.literal("install").executes(c -> preview(c.getSource(), false)))
                    .then(Commands.literal("remove").executes(c -> preview(c.getSource(), true))))
                .then(Commands.literal("install").executes(c -> start(c.getSource(), false)))
                .then(Commands.literal("remove").executes(c -> start(c.getSource(), true)))));
    }

    public static boolean canManage(CommandSourceStack source) {
        if (source.permissions().hasPermission(Permissions.COMMANDS_OWNER)) return true;
        var player = source.getPlayer();
        return player != null && source.source == player.commandSource()
            && source.getServer().isSingleplayerOwner(player.nameAndId());
    }

    private static Path world(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
    }

    public static int preview(CommandSourceStack source) {
        return preview(source, false);
    }

    public static int preview(CommandSourceStack source, boolean remove) {
        if (!canManage(source)) return 0;
        var server = source.getServer();
        if (REQUESTS.containsKey(server)) {
            source.sendFailure(Component.literal("ReSource: a world migration is already scheduled."));
            return 0;
        }
        if (!PREVIEWS.add(server)) {
            source.sendFailure(Component.literal("ReSource: a world preview is already running."));
            return 0;
        }
        try {
            var path = world(server);
            if (!remove) ProviderRetirement.checkDependencies(ProviderRetirement.active());
            var mapping = WorldMappings.resolve(server, path, remove);
            var retirement = ProviderRetirement.capture(server, path, mapping, remove);
            source.sendSuccess(() -> Component.literal("ReSource: " + mapping.installBlocks().size() + " block mappings, "
                + mapping.installItems().size() + " item mappings; " + mapping.returnBlocks().size()
                + " block and " + mapping.returnItems().size() + " item return targets."), false);
            var receipt = WorldTransaction.history(path).resolve("last-result.txt");
            if (Files.isRegularFile(receipt) && Files.size(receipt) <= 8192) {
                String text = Files.readString(receipt).strip();
                source.sendSuccess(() -> Component.literal(text), false);
            }
            server.saveEverything(true, true, true);
            Thread.ofVirtual().name("ReSource world preview").start(() -> {
                try {
                    var result = WorldTransaction.preview(path, mapping, remove, retirement);
                    LOG.info("ReSource world preview: {}", result);
                    server.execute(() -> source.sendSuccess(() -> Component.literal("ReSource preview: " + result), false));
                } catch (Exception ex) {
                    LOG.warn("ReSource world preview refused: {}", ex.getMessage());
                    server.execute(() -> source.sendFailure(Component.literal("ReSource: " + ex.getMessage())));
                } finally { PREVIEWS.remove(server); }
            });
            return 1;
        } catch (IOException | RuntimeException e) {
            PREVIEWS.remove(server);
            source.sendFailure(Component.literal("ReSource: " + e.getMessage()));
            return 0;
        }
    }

    public static int start(CommandSourceStack source, boolean remove) {
        if (!canManage(source)) return 0;
        var server = source.getServer();
        if (PREVIEWS.contains(server)) {
            source.sendFailure(MigrationUiText.WAIT_PREVIEW.text());
            return 0;
        }
        var path = world(server);
        try {
            Path historyDir = WorldTransaction.history(path);
            if (Files.exists(historyDir.resolve("pending.json"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || Files.exists(historyDir.resolve("committed.json"), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Unfinished world transaction. Restart with ReSource installed to recover.");
            if (!remove) ProviderRetirement.checkDependencies(ProviderRetirement.active());
            var mapping = WorldMappings.resolve(server, path, remove);
            var request = new Request(path, mapping, remove, ProviderRetirement.capture(server, path, mapping, remove));
            if (REQUESTS.putIfAbsent(server, request) != null) {
                source.sendFailure(MigrationUiText.ALREADY_STARTED.text());
                return 0;
            }
            server.getPlayerList().broadcastSystemMessage(MigrationUiText.SERVER_STOPPING.text(), false);
            if (source.getPlayer() == null) {
                source.sendSuccess(() -> MigrationUiText.RECEIPT.text(path.getFileName().toString()), false);
            }
            server.halt(false);
            return 1;
        } catch (IOException | RuntimeException e) {
            LOG.warn("ReSource world migration could not start for {}", path.getFileName(), e);
            source.sendFailure(Component.literal("ReSource: " + e.getMessage()));
            return 0;
        }
    }

    /** Invoked just before releasing session.lock, after all level and saved-data I/O has drained. */
    public static void onWorldClosed(MinecraftServer server) {
        var request = REQUESTS.remove(server);
        if (request == null) return;
        String direction = request.remove() ? "remove" : "install";
        try {
            String result = WorldTransaction.execute(request.world(), request.mapping(), request.remove(), request.retirement());
            LOG.info("ReSource world migration complete ({}): {}", direction, result.strip());
        } catch (Exception e) {
            LOG.error("ReSource world migration refused ({}). Keep ReSource installed. {}", direction, e.getMessage(), e);
        }
    }

    /** Both world access factories call this under the lock, before even level.dat is decoded. */
    public static void recoverBeforeOpening(Path world) throws IOException {
        Path root = world.toAbsolutePath().normalize();
        if (WorldTransaction.recoverCommitted(root))
            throw new IOException("ReSource finished an interrupted commit. Check last-result.txt before reopening this world.");
        if (WorldTransaction.recover(root))
            throw new IOException("ReSource restored an interrupted migration. Restart with the previous mod set.");
    }

    private static void beforeStart(ServerAboutToStartEvent e) {
        try {
            var root = world(e.getServer());
            recoverBeforeOpening(root);
            WorldTransaction.invalidateRemovalAfterReopen(root);
        } catch (IOException ex) {
            throw new IllegalStateException("ReSource cannot safely open the world: " + ex.getMessage(), ex);
        }
    }

    private static void afterStop(ServerStoppedEvent e) { REQUESTS.remove(e.getServer()); }
}
