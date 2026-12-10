package dev.latrox.resourceunified.migration.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class MigrationScreen extends MigrationDialog {
    private final MigrationUiPayloads.OpenScreen snapshot;
    private boolean autoAckSent;
    private boolean startInFlight;
    private MigrationUiPayloads.LastResultStatus status;
    private @Nullable MigrationUiText feedback;

    public MigrationScreen(MigrationUiPayloads.OpenScreen snapshot) {
        super((snapshot.prepareRemoval() ? MigrationUiText.REMOVAL : MigrationUiText.SETUP).text(), snapshot.worldName());
        this.snapshot = snapshot;
        this.status = snapshot.pendingTransaction() ? MigrationUiPayloads.LastResultStatus.PENDING : snapshot.lastResultStatus();
    }

    public MigrationUiPayloads.OpenScreen snapshot() {
        return snapshot;
    }

    public boolean hasSentAutoAck() {
        return autoAckSent;
    }

    private boolean needsRecovery() {
        return status == MigrationUiPayloads.LastResultStatus.PENDING || status == MigrationUiPayloads.LastResultStatus.WORKING;
    }

    private boolean hasAction() {
        if (needsRecovery() || !snapshot.mappingError().isEmpty() || feedback == MigrationUiText.FEEDBACK_DENIED) return false;
        return snapshot.prepareRemoval() || snapshot.installItemRules() > 0 || snapshot.installBlockRules() > 0;
    }

    @Override
    protected Component body() {
        if (needsRecovery()) return MigrationUiText.RECOVER.text();
        if (!snapshot.mappingError().isEmpty()) {
            return MigrationUiText.RULES_ERROR.text().append("\n\n").append(Component.literal(snapshot.mappingError())
                .withStyle(ChatFormatting.GRAY));
        }
        if (feedback != null) return feedback.text();
        if (!hasAction()) return MigrationUiText.NO_SOURCES.text();
        return (snapshot.prepareRemoval() ? MigrationUiText.REMOVE_BODY : MigrationUiText.INSTALL_BODY).text()
            .append("\n\n").append((snapshot.singleplayer() ? MigrationUiText.SAVE_LOCAL : MigrationUiText.SAVE_SERVER)
                .text().withStyle(ChatFormatting.GRAY));
    }

    @Override
    protected void init() {
        if (snapshot.autoOpened() && !autoAckSent) {
            autoAckSent = true;
            MigrationUiClient.sendAction(MigrationUiPayloads.Action.ACK_OPENED);
        }

        Button primary = null;
        if (hasAction()) {
            primary = Button.builder((snapshot.prepareRemoval() ? MigrationUiText.BUTTON_REMOVE : MigrationUiText.BUTTON_INSTALL).text(),
                b -> start()).build();
            primary.active = !startInFlight;
        }
        var dismiss = layout((primary == null ? MigrationUiText.CLOSE : MigrationUiText.LATER).text(), primary);
        if (primary != null) dismiss.setTooltip(Tooltip.create(MigrationUiText.REOPEN.text()));
    }

    private void start() {
        if (startInFlight || !hasAction()) return;
        startInFlight = true;
        feedback = MigrationUiText.STARTING;
        boolean remove = snapshot.prepareRemoval();
        MigrationUiClient.armPostStopResult(snapshot.worldName(), remove);
        MigrationUiClient.sendAction(remove ? MigrationUiPayloads.Action.START_REMOVE : MigrationUiPayloads.Action.START_INSTALL);
        rebuildWidgets();
    }

    void applyFeedback(MigrationUiPayloads.ActionFeedback response) {
        status = response.pendingTransaction() ? MigrationUiPayloads.LastResultStatus.PENDING : response.lastResultStatus();
        switch (response.kind()) {
            case MIGRATION_STARTING -> {
                startInFlight = true;
                feedback = MigrationUiText.STARTING;
            }
            case MIGRATION_REFUSED, DENIED -> {
                startInFlight = false;
                feedback = response.kind() == MigrationUiPayloads.FeedbackKind.DENIED
                    ? MigrationUiText.FEEDBACK_DENIED : MigrationUiText.ACTION_REFUSED;
            }
            default -> { return; }
        }
        rebuildWidgets();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return !startInFlight;
    }

    @Override
    public void onClose() {
        if (startInFlight) return;
        if (snapshot.autoOpened()) MigrationUiClient.sendAction(MigrationUiPayloads.Action.DISMISS);
        super.onClose();
    }
}
