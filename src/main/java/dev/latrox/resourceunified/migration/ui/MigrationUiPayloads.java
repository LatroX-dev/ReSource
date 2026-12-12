package dev.latrox.resourceunified.migration.ui;

import dev.latrox.resourceunified.ReSource;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Play-phase network payloads for the ReSource world migration UI.
 *
 * <p>Modelled on {@link dev.latrox.resourceunified.pack.PackIdentitySync}: strictly bounded strings
 * and lists, immutable records, and zero client-only imports so dedicated servers load safely.
 */
public final class MigrationUiPayloads {
    public static final String PROTOCOL_VERSION = "2";
    public static final int MAX_SAMPLES_PER_BUCKET = 16;
    private static final int MAX_WORLD_NAME = 128;
    private static final int MAX_ID = 192;
    private static final int MAX_ERROR = 512;
    private static final int MAX_RECEIPT = 2048;

    private MigrationUiPayloads() {}

    public enum LastResultStatus {
        NONE,
        READY_INSTALL,
        READY_REMOVE,
        REFUSED,
        RESTORED,
        REOPENED,
        PENDING,
        WORKING,
        OTHER;

        static LastResultStatus byOrdinal(int ordinal) {
            LastResultStatus[] all = values();
            return (ordinal >= 0 && ordinal < all.length) ? all[ordinal] : OTHER;
        }
    }

    public enum FeedbackKind {
        PREVIEW_STARTED_INSTALL,
        PREVIEW_STARTED_REMOVE,
        PREVIEW_FAILED,
        MIGRATION_STARTING,
        MIGRATION_REFUSED,
        DENIED;

        static FeedbackKind byOrdinal(int ordinal) {
            FeedbackKind[] all = values();
            return (ordinal >= 0 && ordinal < all.length) ? all[ordinal] : DENIED;
        }
    }

    public enum Action {
        ACK_OPENED,
        DISMISS,
        PREVIEW_INSTALL,
        PREVIEW_REMOVE,
        START_INSTALL,
        START_REMOVE;

        static Action decodeChecked(int ordinal) {
            Action[] all = values();
            if (ordinal < 0 || ordinal >= all.length) {
                throw new IllegalArgumentException("Unknown MigrationUi action ordinal: " + ordinal);
            }
            return all[ordinal];
        }
    }

    public record MappingSample(String from, String to) {
        public MappingSample {
            from = clip(from, MAX_ID);
            to = clip(to, MAX_ID);
        }
    }

    public record OpenScreen(
        boolean autoOpened,
        boolean singleplayer,
        String worldName,
        int installItemRules,
        int installBlockRules,
        int returnItemRules,
        int returnBlockRules,
        List<MappingSample> installItemSamples,
        List<MappingSample> installBlockSamples,
        List<MappingSample> returnItemSamples,
        List<MappingSample> returnBlockSamples,
        String mappingError,
        LastResultStatus lastResultStatus,
        String lastResultText,
        boolean pendingTransaction,
        boolean prepareRemoval
    ) implements CustomPacketPayload {
        public static final Type<OpenScreen> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "migration_ui_open"));

        public static final StreamCodec<FriendlyByteBuf, OpenScreen> STREAM_CODEC =
            StreamCodec.of(OpenScreen::encode, OpenScreen::decode);

        public OpenScreen {
            worldName = clip(worldName, MAX_WORLD_NAME);
            installItemRules = Math.max(0, installItemRules);
            installBlockRules = Math.max(0, installBlockRules);
            returnItemRules = Math.max(0, returnItemRules);
            returnBlockRules = Math.max(0, returnBlockRules);
            installItemSamples = boundedSamples(installItemSamples);
            installBlockSamples = boundedSamples(installBlockSamples);
            returnItemSamples = boundedSamples(returnItemSamples);
            returnBlockSamples = boundedSamples(returnBlockSamples);
            mappingError = clip(mappingError, MAX_ERROR);
            lastResultStatus = lastResultStatus == null ? LastResultStatus.NONE : lastResultStatus;
            lastResultText = clip(lastResultText, MAX_RECEIPT);
        }

        private static void encode(FriendlyByteBuf buf, OpenScreen p) {
            buf.writeBoolean(p.autoOpened);
            buf.writeBoolean(p.singleplayer);
            buf.writeUtf(p.worldName, MAX_WORLD_NAME);
            buf.writeVarInt(p.installItemRules);
            buf.writeVarInt(p.installBlockRules);
            buf.writeVarInt(p.returnItemRules);
            buf.writeVarInt(p.returnBlockRules);
            writeSamples(buf, p.installItemSamples);
            writeSamples(buf, p.installBlockSamples);
            writeSamples(buf, p.returnItemSamples);
            writeSamples(buf, p.returnBlockSamples);
            buf.writeUtf(p.mappingError, MAX_ERROR);
            buf.writeVarInt(p.lastResultStatus.ordinal());
            buf.writeUtf(p.lastResultText, MAX_RECEIPT);
            buf.writeBoolean(p.pendingTransaction);
            buf.writeBoolean(p.prepareRemoval);
        }

        private static OpenScreen decode(FriendlyByteBuf buf) {
            return new OpenScreen(
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readUtf(MAX_WORLD_NAME),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readVarInt(),
                readSamples(buf),
                readSamples(buf),
                readSamples(buf),
                readSamples(buf),
                buf.readUtf(MAX_ERROR),
                LastResultStatus.byOrdinal(buf.readVarInt()),
                buf.readUtf(MAX_RECEIPT),
                buf.readBoolean(),
                buf.readBoolean());
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionFeedback(
        FeedbackKind kind,
        LastResultStatus lastResultStatus,
        String lastResultText,
        boolean pendingTransaction
    ) implements CustomPacketPayload {
        public static final Type<ActionFeedback> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "migration_ui_feedback"));

        public static final StreamCodec<FriendlyByteBuf, ActionFeedback> STREAM_CODEC =
            StreamCodec.of(ActionFeedback::encode, ActionFeedback::decode);

        public ActionFeedback {
            kind = kind == null ? FeedbackKind.DENIED : kind;
            lastResultStatus = lastResultStatus == null ? LastResultStatus.NONE : lastResultStatus;
            if (kind == FeedbackKind.DENIED) {
                lastResultStatus = LastResultStatus.NONE;
                lastResultText = "";
                pendingTransaction = false;
            }
            lastResultText = clip(lastResultText, MAX_RECEIPT);
        }

        private static void encode(FriendlyByteBuf buf, ActionFeedback p) {
            buf.writeVarInt(p.kind.ordinal());
            buf.writeVarInt(p.lastResultStatus.ordinal());
            buf.writeUtf(p.lastResultText, MAX_RECEIPT);
            buf.writeBoolean(p.pendingTransaction);
        }

        private static ActionFeedback decode(FriendlyByteBuf buf) {
            return new ActionFeedback(
                FeedbackKind.byOrdinal(buf.readVarInt()),
                LastResultStatus.byOrdinal(buf.readVarInt()),
                buf.readUtf(MAX_RECEIPT),
                buf.readBoolean());
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record UiAction(Action action) implements CustomPacketPayload {
        public static final Type<UiAction> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(ReSource.ID, "migration_ui_action"));

        public static final StreamCodec<FriendlyByteBuf, UiAction> STREAM_CODEC =
            StreamCodec.of(UiAction::encode, UiAction::decode);

        public UiAction {
            if (action == null) {
                throw new IllegalArgumentException("MigrationUi action must not be null");
            }
        }

        private static void encode(FriendlyByteBuf buf, UiAction p) {
            buf.writeVarInt(p.action.ordinal());
        }

        private static UiAction decode(FriendlyByteBuf buf) {
            return new UiAction(Action.decodeChecked(buf.readVarInt()));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static List<MappingSample> boundedSamples(List<MappingSample> list) {
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        int limit = Math.min(list.size(), MAX_SAMPLES_PER_BUCKET);
        return List.copyOf(list.subList(0, limit));
    }

    private static void writeSamples(FriendlyByteBuf buf, List<MappingSample> samples) {
        int count = Math.min(samples.size(), MAX_SAMPLES_PER_BUCKET);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            MappingSample s = samples.get(i);
            buf.writeUtf(s.from(), MAX_ID);
            buf.writeUtf(s.to(), MAX_ID);
        }
    }

    private static List<MappingSample> readSamples(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > MAX_SAMPLES_PER_BUCKET) {
            throw new IllegalArgumentException("Invalid sample count: " + count);
        }
        List<MappingSample> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(new MappingSample(buf.readUtf(MAX_ID), buf.readUtf(MAX_ID)));
        }
        return out;
    }

    static String clip(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, Math.max(0, maxChars - 3)) + "...";
    }
}
