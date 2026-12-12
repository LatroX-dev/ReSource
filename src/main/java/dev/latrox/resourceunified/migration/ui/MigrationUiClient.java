package dev.latrox.resourceunified.migration.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jspecify.annotations.Nullable;

/**
 * Client-only wiring for the ReSource world migration UI.
 *
 * <p>Loaded strictly when {@code FMLEnvironment.getDist().isClient()} is true so dedicated servers
 * never resolve Minecraft client classes.
 */
final class MigrationUiClient {
    private static final int AUTO_OPEN_SETTLE_TICKS = 2;
    private static final int MAX_WORKING_WAIT_TICKS = 40;

    private static MigrationUiPayloads.@Nullable OpenScreen pendingAutoOpen;
    private static int autoOpenSettleTicks;
    private static @Nullable PendingPostStop pendingPostStop;

    private record PendingPostStop(
        @Nullable Path trustedLocalWorldRoot,
        String worldName,
        boolean remove,
        MigrationUiState.ReceiptSnapshot previous,
        boolean confirmedByServer,
        int waitTicks
    ) {}

    private MigrationUiClient() {}

    static void register(IEventBus modBus) {
        modBus.addListener(MigrationUiClient::onRegisterClientPayloads);
        NeoForge.EVENT_BUS.addListener(MigrationUiClient::onClientTick);
        NeoForge.EVENT_BUS.addListener(MigrationUiClient::onLoggingOut);
        DirectWorldImportClient.register();
    }

    private static void onRegisterClientPayloads(RegisterClientPayloadHandlersEvent event) {
        event.register(MigrationUiPayloads.OpenScreen.TYPE, MigrationUiClient::handleOpenScreen);
        event.register(MigrationUiPayloads.ActionFeedback.TYPE, MigrationUiClient::handleActionFeedback);
    }

    private static void handleOpenScreen(MigrationUiPayloads.OpenScreen payload, IPayloadContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!payload.autoOpened()) {
            pendingAutoOpen = null;
            autoOpenSettleTicks = 0;
            minecraft.setScreen(new MigrationScreen(payload));
            return;
        }
        // Wait for initial world-loading screens to finish before showing the automatic notice,
        // and only send ACK_OPENED once MigrationScreen actually opens on screen.
        pendingAutoOpen = payload;
        autoOpenSettleTicks = 0;
    }

    private static void handleActionFeedback(MigrationUiPayloads.ActionFeedback payload, IPayloadContext context) {
        if (payload.kind() == MigrationUiPayloads.FeedbackKind.MIGRATION_STARTING) {
            if (pendingPostStop != null) {
                pendingPostStop = new PendingPostStop(
                    pendingPostStop.trustedLocalWorldRoot(),
                    pendingPostStop.worldName(),
                    pendingPostStop.remove(),
                    pendingPostStop.previous(),
                    true,
                    0);
            }
        } else if (payload.kind() == MigrationUiPayloads.FeedbackKind.MIGRATION_REFUSED
                || payload.kind() == MigrationUiPayloads.FeedbackKind.DENIED) {
            pendingPostStop = null;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof MigrationScreen screen) {
            screen.applyFeedback(payload);
        }
    }

    static void sendAction(MigrationUiPayloads.Action action) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() != null) {
            ClientPacketDistributor.sendToServer(new MigrationUiPayloads.UiAction(action));
        }
    }

    static void armPostStopResult(String worldName, boolean remove) {
        Minecraft minecraft = Minecraft.getInstance();
        Path trustedWorld = trustedLocalWorldRoot(minecraft);
        String displayWorld = trustedWorld != null && trustedWorld.getFileName() != null
            ? trustedWorld.getFileName().toString()
            : worldName;
        pendingPostStop = new PendingPostStop(trustedWorld, displayWorld, remove,
            trustedWorld == null ? MigrationUiState.ReceiptSnapshot.EMPTY : MigrationUiState.readLastResult(trustedWorld),
            false, 0);
    }

    private static @Nullable Path trustedLocalWorldRoot(Minecraft minecraft) {
        IntegratedServer integrated = minecraft.getSingleplayerServer();
        if (integrated == null) {
            return null;
        }
        Path savesDir = minecraft.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        Path worldRoot = integrated.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        if (worldRoot.getParent() == null || !worldRoot.getParent().equals(savesDir)) {
            return null;
        }
        if (Files.isSymbolicLink(worldRoot)) {
            return null;
        }
        return worldRoot;
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        // Clear any unshown auto-open payload so a dropped connection before screen display
        // never suppresses the first-time notice or leaks into another session.
        pendingAutoOpen = null;
        autoOpenSettleTicks = 0;
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();

        if (pendingAutoOpen != null) {
            if (minecraft.player != null && minecraft.level != null && minecraft.screen == null) {
                autoOpenSettleTicks++;
                if (autoOpenSettleTicks >= AUTO_OPEN_SETTLE_TICKS) {
                    MigrationUiPayloads.OpenScreen toOpen = pendingAutoOpen;
                    pendingAutoOpen = null;
                    autoOpenSettleTicks = 0;
                    minecraft.setScreen(new MigrationScreen(toOpen));
                }
            } else {
                autoOpenSettleTicks = 0;
            }
        }

        if (pendingPostStop != null) {
            IntegratedServer integrated = minecraft.getSingleplayerServer();
            if (pendingPostStop.trustedLocalWorldRoot() != null) {
                if (integrated != null) {
                    // IntegratedServer.halt(false) stops the server and finishes onWorldClosed
                    // (writing last-result.txt before releasing session.lock), while leaving the
                    // client level open until the client explicitly calls disconnect().
                    if (!integrated.isShutdown()) {
                        return;
                    }
                    PendingPostStop state = pendingPostStop;
                    pendingPostStop = null;
                    MigrationUiState.ReceiptSnapshot receipt =
                        MigrationUiState.resultForAttempt(state.previous(),
                            MigrationUiState.readLastResult(state.trustedLocalWorldRoot()), state.remove());
                    minecraft.disconnect(new MigrationResultScreen(
                        new TitleScreen(),
                        state.worldName(),
                        state.remove(),
                        true,
                        receipt.status(),
                        receipt.text(),
                        receipt.pendingTransaction()), false);
                    return;
                }
                if (minecraft.level == null) {
                    Screen current = minecraft.screen;
                    if (current instanceof GenericMessageScreen || current instanceof ProgressScreen) {
                        return;
                    }
                    PendingPostStop state = pendingPostStop;
                    MigrationUiState.ReceiptSnapshot receipt =
                        MigrationUiState.resultForAttempt(state.previous(),
                            MigrationUiState.readLastResult(state.trustedLocalWorldRoot()), state.remove());
                    if (receipt.status() == MigrationUiPayloads.LastResultStatus.WORKING
                            && state.waitTicks() < MAX_WORKING_WAIT_TICKS) {
                        pendingPostStop = new PendingPostStop(
                            state.trustedLocalWorldRoot(),
                            state.worldName(),
                            state.remove(),
                            state.previous(),
                            state.confirmedByServer(),
                            state.waitTicks() + 1);
                        return;
                    }
                    pendingPostStop = null;
                    Screen parent = (current == null || current instanceof DisconnectedScreen)
                        ? new TitleScreen()
                        : current;
                    minecraft.setScreen(new MigrationResultScreen(
                        parent,
                        state.worldName(),
                        state.remove(),
                        true,
                        receipt.status(),
                        receipt.text(),
                        receipt.pendingTransaction()));
                }
            } else if (integrated != null) {
                if (!integrated.isShutdown()) {
                    return;
                }
                PendingPostStop state = pendingPostStop;
                pendingPostStop = null;
                minecraft.disconnect(new MigrationResultScreen(
                    new TitleScreen(),
                    state.worldName(),
                    state.remove(),
                    true,
                    MigrationUiPayloads.LastResultStatus.NONE,
                    "",
                    false), false);
                return;
            } else if (minecraft.level == null) {
                Screen current = minecraft.screen;
                if (current instanceof GenericMessageScreen || current instanceof ProgressScreen) {
                    return;
                }
                PendingPostStop state = pendingPostStop;
                pendingPostStop = null;
                if (!state.confirmedByServer()) {
                    return;
                }
                Screen parent = (current == null || current instanceof DisconnectedScreen)
                    ? new JoinMultiplayerScreen(new TitleScreen())
                    : current;
                minecraft.setScreen(new MigrationResultScreen(
                    parent,
                    state.worldName(),
                    state.remove(),
                    false,
                    MigrationUiPayloads.LastResultStatus.NONE,
                    "",
                    false));
            }
        }
    }
}
