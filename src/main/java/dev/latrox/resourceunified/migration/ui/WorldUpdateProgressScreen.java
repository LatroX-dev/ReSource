package dev.latrox.resourceunified.migration.ui;

import dev.latrox.resourceunified.migration.MigrationProgress;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Responsive client progress screen shown while automatic in-place world migration runs. */
public final class WorldUpdateProgressScreen extends Screen {
    private static final int PROGRESS_BLOCK_HEIGHT = 44;

    private final String worldName;
    private volatile MigrationProgress.Snapshot progress =
        MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING);
    private int left;
    private int top;
    private int cardWidth;
    private int cardHeight;
    private int progressTop;

    public WorldUpdateProgressScreen(String worldName) {
        super(MigrationUiText.AUTO_UPDATE_TITLE.text());
        this.worldName = worldName == null ? "" : worldName;
    }

    public void updateProgress(MigrationProgress.Snapshot snapshot) {
        if (snapshot != null) {
            this.progress = snapshot;
        }
    }

    public MigrationProgress.Snapshot progress() {
        return progress;
    }

    @Override
    protected void init() {
        cardWidth = Math.max(200, Math.min(380, width - 16));
        int padding = 16;
        int innerWidth = cardWidth - 2 * padding;
        int headerHeight = worldName.isEmpty() ? 32 : 46;
        Component body = MigrationUiText.AUTO_UPDATE_BODY.text();
        var text = new MultiLineTextWidget(body, font).setMaxWidth(innerWidth);
        int bodyHeight = text.getHeight();
        cardHeight = headerHeight + bodyHeight + 14 + PROGRESS_BLOCK_HEIGHT + padding;
        left = (width - cardWidth) / 2;
        top = (height - cardHeight) / 2;
        text.setPosition(left + padding, top + headerHeight);
        addRenderableWidget(text);
        progressTop = top + headerHeight + bodyHeight + 14;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public Component getNarrationMessage() {
        var message = Component.empty().append(MigrationUiText.AUTO_UPDATE_TITLE.text()).append(". ");
        if (!worldName.isEmpty()) {
            message.append(MigrationUiText.WORLD.text(worldName)).append(". ");
        }
        return message.append(MigrationUiText.AUTO_UPDATE_BODY.text());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(left, top, left + cardWidth, top + cardHeight, 0xF41B2027);
        graphics.outline(left, top, cardWidth, cardHeight, 0xFF59656C);
        int x = left + 16;
        int max = Math.max(40, cardWidth - 32);
        String titleText = ellipsize(font, MigrationUiText.AUTO_UPDATE_TITLE.text().getString(), max);
        graphics.text(font, titleText, x, top + 14, 0xFFFFFFFF);
        if (!worldName.isEmpty()) {
            String worldLine = ellipsize(font, MigrationUiText.WORLD.text(worldName).getString(), max);
            graphics.text(font, worldLine, x, top + 28, 0xFFBCC7CE);
        }
        drawProgressBlock(graphics, font, x, progressTop, max, progress);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    static void drawProgressBlock(GuiGraphicsExtractor graphics, Font font, int x, int y, int width,
                                  MigrationProgress.Snapshot snapshot) {
        MigrationProgress.Snapshot current = snapshot != null
            ? snapshot
            : MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING);
        String percentText = current.overallPercent() + "%";
        int percentWidth = font.width(percentText);
        int labelMax = Math.max(20, width - percentWidth - 8);
        String stageText = ellipsize(font, MigrationUiText.stageLabel(current.stage()).getString(), labelMax);
        graphics.text(font, stageText, x, y, 0xFFE6EDF3);
        graphics.text(font, percentText, x + width - percentWidth, y, 0xFF7EE787);

        int barY = y + 13;
        int barHeight = 10;
        graphics.fill(x, barY, x + width, barY + barHeight, 0xFF0D1117);
        graphics.outline(x, barY, width, barHeight, 0xFF3D4752);
        int innerWidth = Math.max(0, width - 2);
        int fillWidth = Math.round(innerWidth * current.overallFraction());
        if (fillWidth == 0 && innerWidth >= 4) {
            fillWidth = 4;
        }
        if (fillWidth > 0) {
            graphics.fill(x + 1, barY + 1, x + 1 + Math.min(innerWidth, fillWidth), barY + barHeight - 1, 0xFF3FB984);
        }

        String counters = current.formattedCounters();
        if (!counters.isEmpty()) {
            String line = ellipsize(font, counters, width);
            graphics.text(font, line, x, barY + barHeight + 6, 0xFF9FB0BC);
        }
    }

    private static String ellipsize(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        int ellipsis = font.width("\u2026");
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - ellipsis)) + "\u2026";
    }
}
