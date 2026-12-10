package dev.latrox.resourceunified.migration.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class MigrationResultScreen extends MigrationDialog {
    private final Screen parent;
    private final String worldName;
    private final boolean remove;
    private final boolean singleplayer;
    private final MigrationUiPayloads.LastResultStatus status;
    private final String receiptText;

    public MigrationResultScreen(Screen parent, String worldName, boolean remove, boolean singleplayer,
            MigrationUiPayloads.LastResultStatus status, String receiptText, boolean pendingTransaction) {
        super(heading(singleplayer, pendingTransaction, status), worldName);
        this.parent = parent;
        this.worldName = worldName;
        this.remove = remove;
        this.singleplayer = singleplayer;
        this.status = pendingTransaction ? MigrationUiPayloads.LastResultStatus.PENDING : status;
        this.receiptText = pendingTransaction ? "" : receiptText;
    }

    private static Component heading(boolean singleplayer, boolean pending, MigrationUiPayloads.LastResultStatus status) {
        if (singleplayer && !pending) {
            if (status == MigrationUiPayloads.LastResultStatus.READY_INSTALL) return MigrationUiText.INSTALLED.text();
            if (status == MigrationUiPayloads.LastResultStatus.READY_REMOVE) return MigrationUiText.REMOVED.text();
        }
        return MigrationUiText.RESULT.text();
    }

    public MigrationUiPayloads.LastResultStatus status() {
        return status;
    }

    public boolean isSingleplayer() {
        return singleplayer;
    }

    public String receiptText() {
        return receiptText;
    }

    @Override
    protected Component body() {
        if (!singleplayer) {
            var message = MigrationUiText.SERVER_RESULT.text();
            if (remove) message.append(" ").append(MigrationUiText.REMOVE_STATUS.text());
            return message.append("\n\n").append(MigrationUiText.RECEIPT.text(worldName).withStyle(ChatFormatting.GRAY));
        }
        return switch (status) {
            case READY_INSTALL -> {
                String providers = dev.latrox.resourceunified.migration.ProviderRetirement.receiptProviders(receiptText);
                yield providers.isEmpty() ? MigrationUiText.PLAY.text() : MigrationUiText.RETIRED.text(providers);
            }
            case READY_REMOVE -> MigrationUiText.UNINSTALL.text();
            case PENDING, WORKING -> MigrationUiText.RECOVER.text();
            case RESTORED -> MigrationUiText.RESTORED.text();
            case REFUSED -> {
                var message = MigrationUiText.REFUSED.text();
                receiptText.lines().skip(1).filter(line -> !line.isBlank()).findFirst()
                    .ifPresent(line -> message.append("\n\n").append(Component.literal(line).withStyle(ChatFormatting.GRAY)));
                yield message;
            }
            default -> MigrationUiText.UNCONFIRMED.text().append("\n\n")
                .append(MigrationUiText.RECEIPT.text(worldName).withStyle(ChatFormatting.GRAY));
        };
    }

    @Override
    protected void init() {
        layout(MigrationUiText.CLOSE.text(), null);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
