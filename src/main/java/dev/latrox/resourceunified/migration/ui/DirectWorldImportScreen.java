package dev.latrox.resourceunified.migration.ui;

import dev.latrox.resourceunified.migration.MigrationProgress;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Progress and error screen for direct single-player world import from another instance. */
public final class DirectWorldImportScreen extends Screen {
    public enum Phase {
        PICKING,
        IMPORTING,
        FAILED
    }

    private final Runnable returnToWorldList;
    private Phase phase;
    private String worldName;
    private String errorMessage;
    private volatile MigrationProgress.Snapshot progress =
        MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING);
    private int left;
    private int top;
    private int cardWidth;
    private int cardHeight;
    private int progressTop;
    private Button dismiss;

    DirectWorldImportScreen(Runnable returnToWorldList) {
        super(MigrationUiText.DIRECT_IMPORT_TITLE.text());
        this.returnToWorldList = returnToWorldList;
        this.phase = Phase.PICKING;
        this.worldName = "";
        this.errorMessage = "";
    }

    public Phase phase() {
        return phase;
    }

    public String worldName() {
        return worldName;
    }

    public String errorMessage() {
        return errorMessage;
    }

    void transitionToImporting(String selectedWorldName) {
        this.phase = Phase.IMPORTING;
        this.worldName = selectedWorldName == null ? "" : selectedWorldName;
        this.errorMessage = "";
        this.progress = MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING);
        if (minecraft != null && width > 0 && height > 0) {
            rebuildWidgets();
        }
    }

    void updateProgress(MigrationProgress.Snapshot snapshot) {
        if (snapshot != null) {
            this.progress = snapshot;
        }
    }

    void transitionToFailed(String selectedWorldName, String detail) {
        this.phase = Phase.FAILED;
        this.worldName = selectedWorldName == null ? "" : selectedWorldName;
        this.errorMessage = detail == null ? "" : detail.strip();
        if (minecraft != null && width > 0 && height > 0) {
            rebuildWidgets();
        }
    }

    private Component heading() {
        return phase == Phase.FAILED
            ? MigrationUiText.DIRECT_IMPORT_FAILED_TITLE.text()
            : MigrationUiText.DIRECT_IMPORT_TITLE.text();
    }

    private Component body() {
        return switch (phase) {
            case PICKING -> MigrationUiText.DIRECT_IMPORT_PICKING.text();
            case IMPORTING -> MigrationUiText.DIRECT_IMPORT_IMPORTING.text();
            case FAILED -> {
                var message = MigrationUiText.DIRECT_IMPORT_FAILED_BODY.text();
                if (!errorMessage.isEmpty()) {
                    message.append("\n\n").append(Component.literal(errorMessage).withStyle(ChatFormatting.GRAY));
                }
                yield message;
            }
        };
    }

    @Override
    protected void init() {
        cardWidth = Math.max(160, Math.min(380, width - 16));
        int padding = 14;
        int innerWidth = cardWidth - 2 * padding;
        int headerHeight = worldName.isEmpty() ? 30 : 44;
        int progressExtra = phase == Phase.IMPORTING ? 56 : 0;
        Component content = body();
        var text = new MultiLineTextWidget(content, font).setMaxWidth(innerWidth);
        int bodyHeight = Math.min(text.getHeight(), Math.max(27, height - (headerHeight + 64 + progressExtra)));
        cardHeight = bodyHeight + headerHeight + progressExtra + 48;
        left = (width - cardWidth) / 2;
        top = (height - cardHeight) / 2;
        int x = left + padding;
        int y = top + headerHeight;
        if (text.getHeight() > bodyHeight) {
            addRenderableWidget(new FittingMultiLineTextWidget(
                x, y, innerWidth - AbstractScrollArea.SCROLLBAR_WIDTH, bodyHeight, content, font));
        } else {
            text.setPosition(x, y);
            addRenderableWidget(text);
        }
        progressTop = y + bodyHeight + 12;

        int buttonY = top + cardHeight - padding - 20;
        dismiss = Button.builder(MigrationUiText.CLOSE.text(), b -> onClose())
            .width(Math.min(140, innerWidth))
            .build();
        dismiss.setPosition(left + (cardWidth - dismiss.getWidth()) / 2, buttonY);
        dismiss.active = shouldCloseOnEsc();
        addRenderableWidget(dismiss);
    }

    @Override
    protected void setInitialFocus() {
        if (minecraft.getLastInputType().isKeyboard() && dismiss != null && dismiss.active) {
            setInitialFocus(dismiss);
        }
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return phase == Phase.FAILED;
    }

    @Override
    public void onClose() {
        if (phase == Phase.FAILED) {
            returnToWorldList.run();
        }
    }

    @Override
    public Component getNarrationMessage() {
        var message = Component.empty().append(heading()).append(". ");
        if (!worldName.isEmpty()) {
            message.append(MigrationUiText.WORLD.text(worldName)).append(". ");
        }
        return message.append(body());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(left, top, left + cardWidth, top + cardHeight, 0xF41B2027);
        graphics.outline(left, top, cardWidth, cardHeight, 0xFF59656C);
        int x = left + 14;
        int max = Math.max(20, cardWidth - 28);
        String titleText = heading().getString();
        if (font.width(titleText) > max) {
            titleText = font.plainSubstrByWidth(titleText, Math.max(0, max - font.width("…"))) + "…";
        }
        graphics.text(font, titleText, x, top + 12, 0xFFFFFFFF);
        if (!worldName.isEmpty()) {
            String world = MigrationUiText.WORLD.text(worldName).getString();
            if (font.width(world) > max) {
                world = font.plainSubstrByWidth(world, Math.max(0, max - font.width("…"))) + "…";
            }
            graphics.text(font, world, x, top + 26, 0xFFBCC7CE);
        }
        if (phase == Phase.IMPORTING) {
            WorldUpdateProgressScreen.drawProgressBlock(graphics, font, x, progressTop, max, progress);
        }
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }
}
