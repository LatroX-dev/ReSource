package dev.latrox.resourceunified.pack;

import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.ReSource;
import java.util.function.Consumer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.network.ConfigurationTask;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.configuration.ICustomConfigurationTask;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

/**
 * Verifies deterministic server/client pack-configuration identity during NeoForge's
 * configuration phase so mismatched profiles or custom material declarations fail with a
 * readable diagnostic before entering gameplay.
 */
public final class PackIdentitySync {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String PROTOCOL_VERSION = "1";
    private static final int MAX_STRING = 4096;

    public static final ConfigurationTask.Type TASK_TYPE =
        new ConfigurationTask.Type(Identifier.fromNamespaceAndPath(ReSource.ID, "pack_identity"));

    private PackIdentitySync() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(PackIdentitySync::onRegisterPayloads);
        modBus.addListener(PackIdentitySync::onRegisterConfigurationTasks);
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(PROTOCOL_VERSION);
        registrar.configurationToClient(
            PackIdentityOfferPayload.TYPE,
            PackIdentityOfferPayload.STREAM_CODEC,
            PackIdentitySync::handleOfferOnClient);
        registrar.configurationToServer(
            PackIdentityAckPayload.TYPE,
            PackIdentityAckPayload.STREAM_CODEC,
            PackIdentitySync::handleAckOnServer);
    }

    private static void onRegisterConfigurationTasks(RegisterConfigurationTasksEvent event) {
        var listener = event.getListener();
        if (listener.getConnection().isMemoryConnection()) {
            return;
        }
        if (listener.hasChannel(PackIdentityOfferPayload.TYPE)) {
            event.register(new PackIdentityTask(ReSource.packConfig().identity()));
        }
    }

    private static void handleOfferOnClient(PackIdentityOfferPayload offer, IPayloadContext context) {
        PackConfig.IdentitySnapshot local = ReSource.packConfig().identity();
        ComparisonResult comparison = compare(offer, local);
        if (!comparison.matched()) {
            LOGGER.warn("ReSource pack identity mismatch on client: {}", comparison.reason());
        }
        context.reply(new PackIdentityAckPayload(
            comparison.matched(),
            local.schemaVersion(),
            local.profileId(),
            local.requireClientConfigMatch(),
            local.registryFingerprint(),
            local.configFingerprint(),
            local.declaredSummary()));
    }

    private static void handleAckOnServer(PackIdentityAckPayload ack, IPayloadContext context) {
        PackConfig.IdentitySnapshot server = ReSource.packConfig().identity();
        PackIdentityOfferPayload serverAsOffer = PackIdentityOfferPayload.fromSnapshot(server);
        PackConfig.IdentitySnapshot client = new PackConfig.IdentitySnapshot(
            ack.schemaVersion(),
            ack.profileId(),
            ack.requireClientConfigMatch(),
            ack.registryFingerprint(),
            ack.configFingerprint(),
            ack.declaredSummary());
        ComparisonResult comparison = compare(serverAsOffer, client);
        if (!ack.matched() || !comparison.matched()) {
            String message = comparison.matched()
                ? "ReSource pack identity check rejected by client (server profile '" + server.profileId()
                    + "', client profile '" + client.profileId() + "')."
                : comparison.reason();
            LOGGER.warn("Disconnecting client due to ReSource pack identity mismatch: {}", message);
            context.disconnect(Component.literal(message));
            return;
        }
        LOGGER.info("ReSource pack identity verified for connecting client (profile='{}', registry_fp={})",
            server.profileId(), server.shortRegistryFingerprint());
        context.finishCurrentTask(TASK_TYPE);
    }

    public record ComparisonResult(boolean matched, String reason) {}

    public static ComparisonResult compare(PackIdentityOfferPayload server, PackConfig.IdentitySnapshot client) {
        if (server.schemaVersion() != client.schemaVersion()) {
            return new ComparisonResult(false,
                "ReSource pack schema mismatch: server uses schema v" + server.schemaVersion()
                    + " (profile '" + server.profileId() + "'), client uses schema v" + client.schemaVersion()
                    + " (profile '" + client.profileId() + "'). Update ReSource and config/resourceunified/pack.json.");
        }
        if (!server.registryFingerprint().equals(client.registryFingerprint())) {
            return new ComparisonResult(false,
                "ReSource pack registry identity mismatch: server profile '" + server.profileId()
                    + "' declares [" + server.declaredSummary() + "] (fp:" + shortFp(server.registryFingerprint())
                    + "), client profile '" + client.profileId() + "' declares [" + client.declaredSummary()
                    + "] (fp:" + shortFp(client.registryFingerprint())
                    + "). Copy config/resourceunified/pack.json from the server to the client.");
        }
        boolean requireConfigSync = server.requireClientConfigMatch() || client.requireClientConfigMatch();
        if (requireConfigSync
                && (!server.profileId().equals(client.profileId())
                    || !server.configFingerprint().equals(client.configFingerprint()))) {
            return new ComparisonResult(false,
                "ReSource pack profile mismatch: server expects profile '" + server.profileId()
                    + "' (cfg:" + shortFp(server.configFingerprint())
                    + "), client has profile '" + client.profileId()
                    + "' (cfg:" + shortFp(client.configFingerprint())
                    + "). Synchronize config/resourceunified/pack.json between server and client.");
        }
        return new ComparisonResult(true, "matched");
    }

    private static String shortFp(String fp) {
        return fp.substring(0, Math.min(12, fp.length()));
    }

    private static String truncateAsciiOrUtf8(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, Math.max(0, maxChars - 3)) + "...";
    }

    public record PackIdentityTask(PackConfig.IdentitySnapshot snapshot) implements ICustomConfigurationTask {
        @Override
        public void run(Consumer<CustomPacketPayload> sender) {
            sender.accept(PackIdentityOfferPayload.fromSnapshot(snapshot));
        }

        @Override
        public ConfigurationTask.Type type() {
            return TASK_TYPE;
        }
    }

    public record PackIdentityOfferPayload(
        int schemaVersion,
        String profileId,
        boolean requireClientConfigMatch,
        String registryFingerprint,
        String configFingerprint,
        String declaredSummary
    ) implements CustomPacketPayload {
        public static final Type<PackIdentityOfferPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "pack_identity_offer"));

        public static final StreamCodec<FriendlyByteBuf, PackIdentityOfferPayload> STREAM_CODEC =
            StreamCodec.of(PackIdentityOfferPayload::encode, PackIdentityOfferPayload::decode);

        public PackIdentityOfferPayload {
            profileId = truncateAsciiOrUtf8(profileId, 128);
            registryFingerprint = truncateAsciiOrUtf8(registryFingerprint, 128);
            configFingerprint = truncateAsciiOrUtf8(configFingerprint, 128);
            declaredSummary = truncateAsciiOrUtf8(declaredSummary, MAX_STRING);
        }

        public static PackIdentityOfferPayload fromSnapshot(PackConfig.IdentitySnapshot s) {
            return new PackIdentityOfferPayload(
                s.schemaVersion(), s.profileId(), s.requireClientConfigMatch(),
                s.registryFingerprint(), s.configFingerprint(), s.declaredSummary());
        }

        private static void encode(FriendlyByteBuf buf, PackIdentityOfferPayload p) {
            buf.writeVarInt(p.schemaVersion);
            buf.writeUtf(p.profileId, 128);
            buf.writeBoolean(p.requireClientConfigMatch);
            buf.writeUtf(p.registryFingerprint, 128);
            buf.writeUtf(p.configFingerprint, 128);
            buf.writeUtf(p.declaredSummary, MAX_STRING);
        }

        private static PackIdentityOfferPayload decode(FriendlyByteBuf buf) {
            return new PackIdentityOfferPayload(
                buf.readVarInt(),
                buf.readUtf(128),
                buf.readBoolean(),
                buf.readUtf(128),
                buf.readUtf(128),
                buf.readUtf(MAX_STRING));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PackIdentityAckPayload(
        boolean matched,
        int schemaVersion,
        String profileId,
        boolean requireClientConfigMatch,
        String registryFingerprint,
        String configFingerprint,
        String declaredSummary
    ) implements CustomPacketPayload {
        public static final Type<PackIdentityAckPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "pack_identity_ack"));

        public static final StreamCodec<FriendlyByteBuf, PackIdentityAckPayload> STREAM_CODEC =
            StreamCodec.of(PackIdentityAckPayload::encode, PackIdentityAckPayload::decode);

        public PackIdentityAckPayload {
            profileId = truncateAsciiOrUtf8(profileId, 128);
            registryFingerprint = truncateAsciiOrUtf8(registryFingerprint, 128);
            configFingerprint = truncateAsciiOrUtf8(configFingerprint, 128);
            declaredSummary = truncateAsciiOrUtf8(declaredSummary, MAX_STRING);
        }

        private static void encode(FriendlyByteBuf buf, PackIdentityAckPayload p) {
            buf.writeBoolean(p.matched);
            buf.writeVarInt(p.schemaVersion);
            buf.writeUtf(p.profileId, 128);
            buf.writeBoolean(p.requireClientConfigMatch);
            buf.writeUtf(p.registryFingerprint, 128);
            buf.writeUtf(p.configFingerprint, 128);
            buf.writeUtf(p.declaredSummary, MAX_STRING);
        }

        private static PackIdentityAckPayload decode(FriendlyByteBuf buf) {
            return new PackIdentityAckPayload(
                buf.readBoolean(),
                buf.readVarInt(),
                buf.readUtf(128),
                buf.readBoolean(),
                buf.readUtf(128),
                buf.readUtf(128),
                buf.readUtf(MAX_STRING));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
