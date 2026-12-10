package dev.latrox.resourceunified.client;

import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.api.ReSourceApi;
import dev.latrox.resourceunified.pack.PackConfig;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.ScrollableLayout;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.Nullable;

/**
 * Native NeoForge in-game configuration screen accessible from Mods -&gt; ReSource -&gt; Config.
 * Edits {@code config/resourceunified/pack.json} cleanly without clobbering custom materials,
 * selections, or recipe adapters. When connected to a remote multiplayer server, server-authoritative
 * unification options are locked so local viewer toggles never break {@code PackIdentitySync}.
 */
public final class ReSourceConfigScreen extends Screen {
    private static final int HEADER_HEIGHT = 28;
    private static final int FOOTER_HEIGHT = 44;

    private final @Nullable Screen parent;
    private HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, FOOTER_HEIGHT);

    private PackConfig.UnificationMode unificationMode;
    private boolean unifySingleProviderOres;
    private boolean deduplicateRecipes;
    private boolean hideReplacedItems;
    private boolean canonicalizeSlots;
    private boolean searchAliases;
    private boolean worldgenPages;

    private @Nullable Component statusMessage;
    private @Nullable StringWidget statusWidget;
    private @Nullable ScrollableLayout scrollLayout;
    private int builtWidth = -1;

    public ReSourceConfigScreen(@Nullable Screen parent) {
        super(Component.translatable("screen.resourceunified.config.title"));
        this.parent = parent;
        PackConfig cfg = ReSource.packConfig();
        this.unificationMode = cfg.unificationMode();
        this.unifySingleProviderOres = cfg.unifySingleProviderOres();
        this.deduplicateRecipes = cfg.defaults().deduplicateRecipes();
        this.hideReplacedItems = cfg.emi().hideReplacedItems();
        this.canonicalizeSlots = cfg.emi().canonicalizeSlots();
        this.searchAliases = cfg.emi().searchAliases();
        this.worldgenPages = cfg.emi().worldgenPages();
    }

    private boolean isRemoteMultiplayer() {
        return minecraft != null && minecraft.level != null && minecraft.getSingleplayerServer() == null;
    }

    @Override
    protected void init() {
        clearWidgets();
        this.builtWidth = width;
        this.layout = new HeaderAndFooterLayout(this, HEADER_HEIGHT, FOOTER_HEIGHT);
        boolean remoteMp = isRemoteMultiplayer();
        int colWidth = Math.min(280, Math.max(160, width - 32));
        int btnHeight = 20;

        layout.addToHeader(new StringWidget(title, font), settings -> settings.alignHorizontallyCenter().alignVerticallyMiddle());

        LinearLayout content = LinearLayout.vertical().spacing(4);
        content.defaultCellSetting().alignHorizontallyCenter();

        PackConfig cfg = ReSource.packConfig();
        Component summaryComp = remoteMp
            ? Component.translatable("screen.resourceunified.config.summary_remote",
                ReSourceApi.activeReplacements().size()).withStyle(ChatFormatting.GRAY)
            : Component.translatable("screen.resourceunified.config.summary",
                cfg.profileId(), ReSourceApi.activeReplacements().size(), WorldgenConfig.active().rules().size())
                .withStyle(ChatFormatting.GRAY);
        content.addChild(new MultiLineTextWidget(summaryComp, font).setMaxWidth(colWidth).setCentered(true));

        Component subtitleComp = Component.translatable(remoteMp
            ? "screen.resourceunified.config.subtitle_remote"
            : "screen.resourceunified.config.subtitle").withStyle(ChatFormatting.DARK_GRAY);
        content.addChild(new MultiLineTextWidget(subtitleComp, font).setMaxWidth(colWidth).setCentered(true));

        Tooltip serverLockedTip = remoteMp
            ? Tooltip.create(Component.translatable("screen.resourceunified.config.server_controlled_tooltip"))
            : null;

        CycleButton<PackConfig.UnificationMode> modeBtn = CycleButton.builder(
                (PackConfig.UnificationMode mode) -> Component.literal(mode.key()),
                unificationMode)
            .withValues(PackConfig.UnificationMode.values())
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.unification_mode"),
                (btn, val) -> { unificationMode = val; updateStatus(null); });
        if (remoteMp) {
            modeBtn.active = false;
            modeBtn.setTooltip(serverLockedTip);
        }
        content.addChild(modeBtn);

        CycleButton<Boolean> singleOreBtn = CycleButton.onOffBuilder(unifySingleProviderOres)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.unify_single_provider_ores"),
                (btn, val) -> { unifySingleProviderOres = val; updateStatus(null); });
        if (remoteMp) {
            singleOreBtn.active = false;
            singleOreBtn.setTooltip(serverLockedTip);
        }
        content.addChild(singleOreBtn);

        CycleButton<Boolean> dedupBtn = CycleButton.onOffBuilder(deduplicateRecipes)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.deduplicate_recipes"),
                (btn, val) -> { deduplicateRecipes = val; updateStatus(null); });
        if (remoteMp) {
            dedupBtn.active = false;
            dedupBtn.setTooltip(serverLockedTip);
        }
        content.addChild(dedupBtn);

        content.addChild(CycleButton.onOffBuilder(hideReplacedItems)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.emi_hide_replaced"),
                (btn, val) -> { hideReplacedItems = val; updateStatus(null); }));

        content.addChild(CycleButton.onOffBuilder(canonicalizeSlots)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.emi_canonicalize_slots"),
                (btn, val) -> { canonicalizeSlots = val; updateStatus(null); }));

        CycleButton<Boolean> aliasBtn = CycleButton.onOffBuilder(searchAliases)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.emi_search_aliases"),
                (btn, val) -> { searchAliases = val; updateStatus(null); });
        aliasBtn.setTooltip(Tooltip.create(Component.translatable("screen.resourceunified.config.search_aliases_tooltip")));
        content.addChild(aliasBtn);

        content.addChild(CycleButton.onOffBuilder(worldgenPages)
            .create(0, 0, colWidth, btnHeight,
                Component.translatable("screen.resourceunified.config.emi_worldgen_pages"),
                (btn, val) -> { worldgenPages = val; updateStatus(null); }));

        int contentMaxHeight = Math.max(40, height - HEADER_HEIGHT - FOOTER_HEIGHT);
        scrollLayout = new ScrollableLayout(minecraft, content, contentMaxHeight);
        scrollLayout.setMinWidth(colWidth);
        layout.addToContents(scrollLayout);

        LinearLayout footer = LinearLayout.vertical().spacing(4);
        footer.defaultCellSetting().alignHorizontallyCenter();
        statusWidget = new StringWidget(statusMessage != null ? statusMessage : Component.empty(), font)
            .setMaxWidth(Math.max(120, width - 16));
        footer.addChild(statusWidget);

        int btnWidth = (colWidth - 8) / 2;
        LinearLayout buttons = LinearLayout.horizontal().spacing(8);
        buttons.addChild(Button.builder(Component.translatable("screen.resourceunified.config.save"), btn -> save())
            .width(btnWidth).build());
        buttons.addChild(Button.builder(CommonComponents.GUI_DONE, btn -> onClose())
            .width(colWidth - btnWidth - 8).build());
        footer.addChild(buttons);
        layout.addToFooter(footer);

        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        if (builtWidth > 0 && builtWidth != width) {
            rebuildWidgets();
            return;
        }
        if (statusWidget != null) {
            statusWidget.setMaxWidth(Math.max(120, width - 16));
        }
        if (scrollLayout != null) {
            // Arrange content first so content.getHeight() is populated before setMaxHeight clamps container height.
            scrollLayout.arrangeElements();
            scrollLayout.setMaxHeight(Math.max(40, height - HEADER_HEIGHT - FOOTER_HEIGHT));
        }
        layout.arrangeElements();
    }

    private void updateStatus(@Nullable Component message) {
        this.statusMessage = message;
        if (this.statusWidget != null) {
            this.statusWidget.setMessage(message != null ? message : Component.empty());
            repositionElements();
        }
    }

    private void save() {
        Path configPath = PackConfig.resolveConfigPath(FMLPaths.CONFIGDIR.get());
        PackConfig.EmiOptions emiOptions = new PackConfig.EmiOptions(
            hideReplacedItems, canonicalizeSlots, searchAliases, worldgenPages);
        try {
            if (isRemoteMultiplayer()) {
                PackConfig.saveEmiOptions(configPath, emiOptions);
                PackConfig current = ReSource.packConfig();
                ReSource.updatePackConfig(current.withUiOptions(
                    current.unificationMode(), current.unifySingleProviderOres(),
                    current.defaults().deduplicateRecipes(), emiOptions));
            } else {
                PackConfig.saveUiOptions(
                    configPath,
                    unificationMode,
                    unifySingleProviderOres,
                    deduplicateRecipes,
                    emiOptions);
                ReSource.updatePackConfig(ReSource.packConfig().withUiOptions(
                    unificationMode, unifySingleProviderOres, deduplicateRecipes, emiOptions));
            }
            updateStatus(Component.translatable("screen.resourceunified.config.saved")
                .withStyle(ChatFormatting.GREEN));
        } catch (IOException | RuntimeException ex) {
            String detail = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            updateStatus(Component.translatable("screen.resourceunified.config.save_failed", detail)
                .withStyle(ChatFormatting.RED));
            return;
        }
        OreAvailability.notifyClientListeners();
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }
}
