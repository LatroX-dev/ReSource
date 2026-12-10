package dev.latrox.resourceunified.migration.ui;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.migration.DirectWorldImport;
import dev.latrox.resourceunified.migration.WorldMappings;
import dev.latrox.resourceunified.migration.WorldMigration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

/**
 * Server-authoritative lifecycle, network registration, and command subnode for the native
 * ReSource world migration UI.
 *
 * <p>Client-only hooks live in {@link MigrationUiClient} and are only loaded on {@code Dist.CLIENT}.
 */
public final class MigrationUi {
    private static final Logger LOGGER = LogUtils.getLogger();

    private MigrationUi() {}

    /** Checked under the session lock, before vanilla writes the first level.dat. */
    public static boolean isFreshSaveDirectory(Path worldRoot) {
        try (var entries = Files.newDirectoryStream(worldRoot)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (name.equals("session.lock") && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                if (name.equals("datapacks") && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                // Empty start directories are harmless. Any other file, unknown storage or symlink
                // could belong to an existing world whose level.dat and fallback were lost.
                try (var descendants = Files.walk(entry)) {
                    if (descendants.anyMatch(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))) return false;
                }
            }
            return true;
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Could not verify an empty save directory at {}", worldRoot, error);
            return false;
        }
    }

    public static void markNewWorld(Path worldRoot) {
        MigrationUiState.markNewWorld(worldRoot);
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(MigrationUi::onRegisterPayloads);
        NeoForge.EVENT_BUS.addListener(MigrationUi::onPlayerLoggedIn);
        if (FMLEnvironment.getDist().isClient()) {
            MigrationUiClient.register(modBus);
        }
    }

    public static LiteralArgumentBuilder<CommandSourceStack> uiCommand() {
        return Commands.literal("ui")
            .requires(WorldMigration::canManage)
            .executes(MigrationUi::executeUiCommand);
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(MigrationUiPayloads.PROTOCOL_VERSION);
        registrar.playToClient(
            MigrationUiPayloads.OpenScreen.TYPE,
            MigrationUiPayloads.OpenScreen.STREAM_CODEC);
        registrar.playToClient(
            MigrationUiPayloads.ActionFeedback.TYPE,
            MigrationUiPayloads.ActionFeedback.STREAM_CODEC);
        registrar.playToServer(
            MigrationUiPayloads.UiAction.TYPE,
            MigrationUiPayloads.UiAction.STREAM_CODEC,
            MigrationUi::handleUiActionOnServer);
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || DirectWorldImport.automaticEnabled()) {
            return;
        }
        CommandSourceStack source = player.createCommandSourceStack();
        if (!WorldMigration.canManage(source)) {
            return;
        }
        MinecraftServer server = source.getServer();
        Path worldRoot = worldRoot(server);
        if (MigrationUiState.isPromptHandled(worldRoot)) {
            return;
        }
        if (!player.connection.hasChannel(MigrationUiPayloads.OpenScreen.TYPE)) {
            return;
        }
        // Do not persist the per-world handled marker here; wait for client ACK_OPENED or DISMISS
        // so a dropped connection before the screen actually opens never suppresses the notice.
        PacketDistributor.sendToPlayer(player, buildSnapshot(server, worldRoot, true));
    }

    private static int executeUiCommand(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        if (!WorldMigration.canManage(source)) {
            source.sendFailure(MigrationUiText.FEEDBACK_DENIED.text());
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(MigrationUiText.CMD_PLAYER_ONLY.text());
            return 0;
        }
        if (!player.connection.hasChannel(MigrationUiPayloads.OpenScreen.TYPE)) {
            source.sendFailure(MigrationUiText.CMD_NO_CHANNEL.text());
            return 0;
        }
        MinecraftServer server = source.getServer();
        Path worldRoot = worldRoot(server);
        PacketDistributor.sendToPlayer(player, buildSnapshot(server, worldRoot, false));
        return 1;
    }

    private static void handleUiActionOnServer(MigrationUiPayloads.UiAction payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        CommandSourceStack source = player.createCommandSourceStack();
        MinecraftServer server = source.getServer();
        Path worldRoot = worldRoot(server);
        if (!WorldMigration.canManage(source)) {
            LOGGER.warn("Rejected unauthorized ReSource migration UI action {} from player {} ({})",
                payload.action(), player.getGameProfile().name(), player.getStringUUID());
            player.sendSystemMessage(MigrationUiText.FEEDBACK_DENIED.text());
            if (player.connection.hasChannel(MigrationUiPayloads.ActionFeedback.TYPE)) {
                MigrationUiState.ReceiptSnapshot receipt = MigrationUiState.readLastResult(worldRoot);
                PacketDistributor.sendToPlayer(player, new MigrationUiPayloads.ActionFeedback(
                    MigrationUiPayloads.FeedbackKind.DENIED,
                    receipt.status(),
                    receipt.text(),
                    receipt.pendingTransaction()));
            }
            return;
        }

        switch (payload.action()) {
            case ACK_OPENED -> MigrationUiState.markHandled(worldRoot, player, "opened");
            case DISMISS -> MigrationUiState.markHandled(worldRoot, player, "later");
            case PREVIEW_INSTALL -> runPreview(player, source, worldRoot, false);
            case PREVIEW_REMOVE -> runPreview(player, source, worldRoot, true);
            case START_INSTALL -> runStart(player, source, worldRoot, false);
            case START_REMOVE -> runStart(player, source, worldRoot, true);
        }
    }

    private static void runPreview(ServerPlayer player, CommandSourceStack source, Path worldRoot, boolean remove) {
        int result = WorldMigration.preview(source, remove);
        if (player.connection.hasChannel(MigrationUiPayloads.ActionFeedback.TYPE)) {
            MigrationUiState.ReceiptSnapshot receipt = MigrationUiState.readLastResult(worldRoot);
            MigrationUiPayloads.FeedbackKind kind = result > 0
                ? (remove
                    ? MigrationUiPayloads.FeedbackKind.PREVIEW_STARTED_REMOVE
                    : MigrationUiPayloads.FeedbackKind.PREVIEW_STARTED_INSTALL)
                : MigrationUiPayloads.FeedbackKind.PREVIEW_FAILED;
            PacketDistributor.sendToPlayer(player, new MigrationUiPayloads.ActionFeedback(
                kind,
                receipt.status(),
                receipt.text(),
                receipt.pendingTransaction()));
        }
    }

    private static void runStart(ServerPlayer player, CommandSourceStack source, Path worldRoot, boolean remove) {
        MigrationUiState.markHandled(worldRoot, player, remove ? "remove" : "install");
        int result = WorldMigration.start(source, remove);
        if (player.connection.hasChannel(MigrationUiPayloads.ActionFeedback.TYPE)) {
            MigrationUiState.ReceiptSnapshot receipt = MigrationUiState.readLastResult(worldRoot);
            MigrationUiPayloads.FeedbackKind kind = result > 0
                ? MigrationUiPayloads.FeedbackKind.MIGRATION_STARTING
                : MigrationUiPayloads.FeedbackKind.MIGRATION_REFUSED;
            PacketDistributor.sendToPlayer(player, new MigrationUiPayloads.ActionFeedback(
                kind,
                receipt.status(),
                receipt.text(),
                receipt.pendingTransaction()));
        }
    }

    private static MigrationUiPayloads.OpenScreen buildSnapshot(MinecraftServer server, Path worldRoot, boolean autoOpened) {
        String worldName = worldRoot.getFileName() != null ? worldRoot.getFileName().toString() : "world";
        boolean singleplayer = !server.isDedicatedServer();
        MigrationUiState.ReceiptSnapshot receipt = MigrationUiState.readLastResult(worldRoot);
        boolean prepareRemoval = MigrationUiState.shouldPrepareRemoval(worldRoot, receipt);
        try {
            WorldMappings mappings = WorldMappings.resolve(server, worldRoot, prepareRemoval);
            var installItems = mappings.installItems();
            var installBlocks = mappings.installBlocks();
            return new MigrationUiPayloads.OpenScreen(
                autoOpened,
                singleplayer,
                worldName,
                installItems.size(),
                installBlocks.size(),
                mappings.returnItems().size(),
                mappings.returnBlocks().size(),
                sampleEntries(installItems),
                sampleEntries(installBlocks),
                sampleEntries(mappings.returnItems()),
                sampleEntries(mappings.returnBlocks()),
                "",
                receipt.status(),
                receipt.text(),
                receipt.pendingTransaction(),
                prepareRemoval);
        } catch (IOException | RuntimeException ex) {
            LOGGER.warn("Unable to resolve WorldMappings for UI snapshot of {}: {}", worldName, ex.getMessage());
            return new MigrationUiPayloads.OpenScreen(
                autoOpened,
                singleplayer,
                worldName,
                0,
                0,
                0,
                0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(),
                receipt.status(),
                receipt.text(),
                receipt.pendingTransaction(),
                prepareRemoval);
        }
    }

    private static List<MigrationUiPayloads.MappingSample> sampleEntries(Map<String, String> entries) {
        if (entries.isEmpty()) {
            return List.of();
        }
        List<MigrationUiPayloads.MappingSample> samples =
            new ArrayList<>(Math.min(entries.size(), MigrationUiPayloads.MAX_SAMPLES_PER_BUCKET));
        for (var entry : entries.entrySet()) {
            if (samples.size() >= MigrationUiPayloads.MAX_SAMPLES_PER_BUCKET) {
                break;
            }
            samples.add(new MigrationUiPayloads.MappingSample(entry.getKey(), entry.getValue()));
        }
        return samples;
    }

    private static Path worldRoot(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
    }
}
