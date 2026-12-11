package dev.latrox.resourceunified;

import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import dev.latrox.resourceunified.mixin.CreativeTabCacheAccess;
import io.netty.buffer.ByteBuf;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;

/** Exposes the current server's natural ore outputs to client-side integrations. */
public final class OreAvailability {
    private static final Logger LOGGER = LogUtils.getLogger();
    private record CachedSnapshot(Set<ResourceKey<Level>> loadedDimensions, Snapshot snapshot) {}
    private static final Map<MinecraftServer, CachedSnapshot> serverSnapshots = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Set<Identifier> clientNaturalItems = Set.of();
    private static volatile Set<Identifier> clientActiveForms = Set.of();
    private static volatile Map<Identifier, Identifier> clientReplacements = Map.of();
    private static volatile List<NativeOrePlacements.OreGenEntry> clientWorldgenEntries = List.of();
    private static volatile boolean clientSynced = false;
    private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Runnable> logoutListeners = new CopyOnWriteArrayList<>();

    private OreAvailability() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(OreAvailability::registerPayload);
        NeoForge.EVENT_BUS.addListener(OreAvailability::sync);
        NeoForge.EVENT_BUS.addListener(NativeOrePlacements::onServerTags);
    }

    /** Immutable item IDs for naturally placed ore blocks and their drops on the connected server. */
    public static Set<Identifier> clientNaturalItems() {
        return clientNaturalItems;
    }

    public static Set<Identifier> clientActiveForms() {
        return clientActiveForms;
    }

    /** Server-resolved canonical item replacements for client-side viewer integration (empty when externally managed). */
    public static Map<Identifier, Identifier> clientReplacements() {
        return clientReplacements;
    }

    /** Live ore-generation metadata synced for standalone viewer pages (empty when externally managed). */
    public static List<NativeOrePlacements.OreGenEntry> clientWorldgenEntries() {
        return clientWorldgenEntries;
    }

    /** Returns cached server-side worldgen metadata, computing it once on the server thread after levels are loaded. */
    public static List<NativeOrePlacements.OreGenEntry> serverWorldgenEntries(MinecraftServer server) {
        if (!server.getAllLevels().iterator().hasNext()) {
            return List.of();
        }
        return computeSnapshot(server).worldgen();
    }

    /** Returns already-cached server-side worldgen metadata without accessing server levels off-thread. */
    public static List<NativeOrePlacements.OreGenEntry> cachedServerWorldgenEntries(MinecraftServer server) {
        CachedSnapshot cached = serverSnapshots.get(server);
        return cached != null ? cached.snapshot().worldgen() : List.of();
    }

    private static Snapshot computeSnapshot(MinecraftServer server) {
        Set<ResourceKey<Level>> currentDims = Set.copyOf(server.levelKeys());
        CachedSnapshot existing = serverSnapshots.get(server);
        if (existing != null && existing.loadedDimensions().equals(currentDims)) {
            return existing.snapshot();
        }
        Snapshot built = new Snapshot(
            NativeOrePlacements.collectNaturalItems(server).stream().sorted().toList(),
            PackGameplayHooks.activeForms().stream().sorted().toList(),
            PackGameplayHooks.clientReplacements(),
            NativeOrePlacements.collectWorldgenEntries(server));
        serverSnapshots.put(server, new CachedSnapshot(currentDims, built));
        return built;
    }

    /** Returns {@code true} once the connected server has synced at least one availability snapshot. */
    public static boolean isClientSynced() {
        return clientSynced;
    }

    /** Called on the game thread when a connected server sends different material availability. */
    public static void onClientUpdate(Runnable listener) {
        listeners.addIfAbsent(Objects.requireNonNull(listener));
    }

    /** Called on the client thread when disconnecting from a world or server. */
    public static void onClientLogout(Runnable listener) {
        logoutListeners.addIfAbsent(Objects.requireNonNull(listener));
    }

    /** Notifies client viewers (EMI/JEI) to re-apply local display toggles immediately. */
    public static void notifyClientListeners() {
        runListeners(listeners, "client availability update");
    }

    private static void runListeners(CopyOnWriteArrayList<Runnable> list, String phase) {
        for (Runnable listener : list) {
            try {
                listener.run();
            } catch (RuntimeException | LinkageError ex) {
                LOGGER.warn("ReSource {} listener failed", phase, ex);
            }
        }
    }

    private static void registerPayload(RegisterPayloadHandlersEvent event) {
        event.registrar("5").optional().playToClient(Snapshot.TYPE, Snapshot.CODEC,
            (snapshot, context) -> updateClient(
                Set.copyOf(snapshot.items()),
                Set.copyOf(snapshot.active()),
                Map.copyOf(snapshot.replacements()),
                List.copyOf(snapshot.worldgen())));
    }

    private static void sync(OnDatapackSyncEvent event) {
        var players = event.getPlayerList();
        var server = players.getServer();
        if (event.getPlayer() == null) serverSnapshots.remove(server);
        var recipients = event.getRelevantPlayers().filter(player -> player.connection.hasChannel(Snapshot.TYPE)).toList();
        if (recipients.isEmpty()) return;
        // Send immediately inside OnDatapackSyncEvent (before vanilla sends tags and recipes) so
        // EMI and JEI receive populated replacements, aliases and ore pages before building indexes.
        var payload = computeSnapshot(server);
        for (var player : recipients) {
            if (!player.hasDisconnected()) PacketDistributor.sendToPlayer(player, payload);
        }
    }

    private static void updateClient(Set<Identifier> natural, Set<Identifier> active,
                                     Map<Identifier, Identifier> replacements,
                                     List<NativeOrePlacements.OreGenEntry> worldgen) {
        boolean firstSync = !clientSynced;
        boolean changed = firstSync
            || !clientNaturalItems.equals(natural) || !clientActiveForms.equals(active)
            || !clientReplacements.equals(replacements) || !clientWorldgenEntries.equals(worldgen);
        clientSynced = true;
        if (!changed) return;
        setClientAvailability(natural, active, replacements, worldgen);
        runListeners(listeners, "client availability update");
    }

    private static void setClientAvailability(Set<Identifier> natural, Set<Identifier> active,
                                              Map<Identifier, Identifier> replacements,
                                              List<NativeOrePlacements.OreGenEntry> worldgen) {
        clientNaturalItems = natural;
        clientActiveForms = active;
        clientReplacements = replacements;
        clientWorldgenEntries = worldgen;
        CreativeTabCacheAccess.resourceunified$invalidate(null);
    }

    static void encodeOreGenEntry(ByteBuf buf, NativeOrePlacements.OreGenEntry entry) {
        Snapshot.ORE_GEN_ENTRY.encode(buf, entry);
    }

    static NativeOrePlacements.OreGenEntry decodeOreGenEntry(ByteBuf buf) {
        return Snapshot.ORE_GEN_ENTRY.decode(buf);
    }

    private record Snapshot(List<Identifier> items, List<Identifier> active,
                            Map<Identifier, Identifier> replacements,
                            List<NativeOrePlacements.OreGenEntry> worldgen)
            implements CustomPacketPayload {
        static final Type<Snapshot> TYPE = new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "material_availability"));
        static final StreamCodec<ByteBuf, List<Identifier>> IDS = Identifier.STREAM_CODEC.apply(ByteBufCodecs.list());
        static final StreamCodec<ByteBuf, Map<Identifier, Identifier>> REPLACEMENTS =
            ByteBufCodecs.map(java.util.LinkedHashMap::new, Identifier.STREAM_CODEC, Identifier.STREAM_CODEC);
        static final StreamCodec<ByteBuf, byte[]> DENSITY_BINS = ByteBufCodecs.byteArray(256);
        static final StreamCodec<ByteBuf, NativeOrePlacements.OreGenEntry> ORE_GEN_ENTRY = new StreamCodec<>() {
            @Override
            public NativeOrePlacements.OreGenEntry decode(ByteBuf buf) {
                Identifier ore = Identifier.STREAM_CODEC.decode(buf);
                Identifier drop = Identifier.STREAM_CODEC.decode(buf);
                Identifier dim = Identifier.STREAM_CODEC.decode(buf);
                int minY = ByteBufCodecs.VAR_INT.decode(buf);
                int maxY = ByteBufCodecs.VAR_INT.decode(buf);
                String dist = ByteBufCodecs.STRING_UTF8.decode(buf);
                String summary = ByteBufCodecs.STRING_UTF8.decode(buf);
                int plotMinY = ByteBufCodecs.VAR_INT.decode(buf);
                int plotMaxY = ByteBufCodecs.VAR_INT.decode(buf);
                int peakMinY = ByteBufCodecs.VAR_INT.decode(buf);
                int peakMaxY = ByteBufCodecs.VAR_INT.decode(buf);
                byte[] densityBins = DENSITY_BINS.decode(buf);
                return new NativeOrePlacements.OreGenEntry(
                    ore, drop, dim, minY, maxY, dist, summary,
                    plotMinY, plotMaxY, peakMinY, peakMaxY, densityBins);
            }

            @Override
            public void encode(ByteBuf buf, NativeOrePlacements.OreGenEntry entry) {
                Identifier.STREAM_CODEC.encode(buf, entry.oreBlock());
                Identifier.STREAM_CODEC.encode(buf, entry.dropItem());
                Identifier.STREAM_CODEC.encode(buf, entry.dimension());
                ByteBufCodecs.VAR_INT.encode(buf, entry.minY());
                ByteBufCodecs.VAR_INT.encode(buf, entry.maxY());
                ByteBufCodecs.STRING_UTF8.encode(buf, entry.distribution());
                ByteBufCodecs.STRING_UTF8.encode(buf, entry.summary());
                ByteBufCodecs.VAR_INT.encode(buf, entry.plotMinY());
                ByteBufCodecs.VAR_INT.encode(buf, entry.plotMaxY());
                ByteBufCodecs.VAR_INT.encode(buf, entry.peakMinY());
                ByteBufCodecs.VAR_INT.encode(buf, entry.peakMaxY());
                DENSITY_BINS.encode(buf, entry.densityBins());
            }
        };
        static final StreamCodec<ByteBuf, List<NativeOrePlacements.OreGenEntry>> WORLDGEN =
            ORE_GEN_ENTRY.apply(ByteBufCodecs.list());
        static final StreamCodec<ByteBuf, Snapshot> CODEC = StreamCodec.composite(
            IDS, Snapshot::items,
            IDS, Snapshot::active,
            REPLACEMENTS, Snapshot::replacements,
            WORLDGEN, Snapshot::worldgen,
            Snapshot::new);

        @Override
        public Type<Snapshot> type() {
            return TYPE;
        }
    }

    @EventBusSubscriber(modid = ReSource.ID, value = Dist.CLIENT)
    public static final class ClientEvents {
        @SubscribeEvent
        public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            if (Minecraft.getInstance().getSingleplayerServer() == null) {
                // Prevent leftover state from an aborted local world-creation screen from leaking into multiplayer.
                PackGameplayHooks.clearServerState();
            }
        }

        @SubscribeEvent
        public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            // EMI clears its index on disconnect. An asynchronous reload here would read the departing level.
            clientSynced = false;
            setClientAvailability(Set.of(), Set.of(), Map.of(), List.of());
            runListeners(logoutListeners, "client logout");
        }
    }
}
