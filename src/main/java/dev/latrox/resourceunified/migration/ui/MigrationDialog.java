package dev.latrox.resourceunified.migration.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** A world-specific prompt with one decision and a way to leave it. */
abstract class MigrationDialog extends Screen {
    private final String worldName;
    private int left;
    private int top;
    private int cardWidth;
    private int cardHeight;
    private Button dismiss;

    MigrationDialog(Component title, String worldName) {
        super(title);
        this.worldName = worldName;
    }

    protected abstract Component body();

    final Button layout(Component dismissLabel, @Nullable Button primary) {
        cardWidth = Math.max(160, Math.min(344, width - 16));
        int padding = 14;
        int innerWidth = cardWidth - 2 * padding;
        Component content = body();
        var text = new MultiLineTextWidget(content, font).setMaxWidth(innerWidth);
        int bodyHeight = Math.min(text.getHeight(), Math.max(27, height - 108));
        cardHeight = bodyHeight + 92;
        left = (width - cardWidth) / 2;
        top = (height - cardHeight) / 2;
        int x = left + padding;
        int y = top + 44;
        if (text.getHeight() > bodyHeight) {
            addRenderableWidget(new FittingMultiLineTextWidget(x, y, innerWidth - AbstractScrollArea.SCROLLBAR_WIDTH,
                bodyHeight, content, font));
        } else {
            text.setPosition(x, y);
            addRenderableWidget(text);
        }

        int buttonY = top + cardHeight - padding - 20;
        dismiss = Button.builder(dismissLabel, b -> onClose()).build();
        if (primary != null) {
            int secondaryWidth = Math.min(94, innerWidth / 3);
            int primaryWidth = innerWidth - secondaryWidth - 6;
            primary.setPosition(x, buttonY);
            primary.setWidth(primaryWidth);
            addRenderableWidget(primary);
            dismiss.setWidth(secondaryWidth);
            dismiss.setPosition(x + primaryWidth + 6, buttonY);
        } else {
            dismiss.setWidth(Math.min(140, innerWidth));
            dismiss.setPosition(left + (cardWidth - dismiss.getWidth()) / 2, buttonY);
        }
        dismiss.active = shouldCloseOnEsc();
        return addRenderableWidget(dismiss);
    }

    @Override
    protected void setInitialFocus() {
        if (minecraft.getLastInputType().isKeyboard() && dismiss != null && dismiss.active) setInitialFocus(dismiss);
    }

    @Override
    public Component getNarrationMessage() {
        return Component.empty().append(getTitle()).append(". ")
            .append(MigrationUiText.WORLD.text(worldName)).append(". ").append(body());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(left, top, left + cardWidth, top + cardHeight, 0xF41B2027);
        graphics.outline(left, top, cardWidth, cardHeight, 0xFF59656C);
        int x = left + 14;
        int max = Math.max(20, cardWidth - 28);
        String heading = getTitle().getString();
        if (font.width(heading) > max) heading = font.plainSubstrByWidth(heading, Math.max(0, max - font.width("…"))) + "…";
        graphics.text(font, heading, x, top + 12, 0xFFFFFFFF);
        String world = MigrationUiText.WORLD.text(worldName).getString();
        if (font.width(world) > max) world = font.plainSubstrByWidth(world, Math.max(0, max - font.width("…"))) + "…";
        graphics.text(font, world, x, top + 26, 0xFFBCC7CE);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }
}
