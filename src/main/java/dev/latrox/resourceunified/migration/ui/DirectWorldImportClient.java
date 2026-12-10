package dev.latrox.resourceunified.migration.ui;

import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.migration.DirectWorldImport;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.util.FileUtil;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import org.slf4j.Logger;

/**
 * Client-only single-player world-list entry for direct world import from another stopped instance.
 *
 * <p>Loaded strictly through {@link MigrationUiClient} under {@code FMLEnvironment.getDist().isClient()}
 * so dedicated servers never resolve client UI or LWJGL TinyFD classes.
 */
public final class DirectWorldImportClient {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_BASE_NAME_LENGTH = 180;
    private static final int MAX_COLLISION_ATTEMPTS = 10_000;
    private static final String FALLBACK_WORLD_NAME = "imported_world";

    private static final AtomicBoolean IN_PROGRESS = new AtomicBoolean(false);
    private static final WeakHashMap<SelectWorldScreen, HeaderBinding> BINDINGS = new WeakHashMap<>();

    private static volatile FolderPicker folderPicker = DirectWorldImportClient::openNativeFolderPicker;

    @FunctionalInterface
    public interface FolderPicker {
        @Nullable Path pickFolder(String title, @Nullable Path initialDirectory);
    }

    private record HeaderBinding(@Nullable EditBox searchBox, Button importButton) {}

    private DirectWorldImportClient() {}

    /** Only profiles using the separate-folder workflow need the picker in world selection. */
    public static boolean manualImportEnabled() {
        return DirectWorldImport.enabled() && !DirectWorldImport.automaticEnabled();
    }

    static void register() {
        NeoForge.EVENT_BUS.addListener(DirectWorldImportClient::onScreenInit);
        NeoForge.EVENT_BUS.addListener(DirectWorldImportClient::onScreenRenderPre);
    }

    /** Replaces the native folder picker for isolated QA; pass {@code null} to restore TinyFD. */
    public static void setFolderPicker(@Nullable FolderPicker picker) {
        folderPicker = picker != null ? picker : DirectWorldImportClient::openNativeFolderPicker;
    }

    private static void onScreenInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof SelectWorldScreen screen)) {
            return;
        }
        if (!manualImportEnabled()) {
            return;
        }

        EditBox searchBox = null;
        WorldSelectionList worldList = null;
        for (GuiEventListener listener : event.getListenersList()) {
            if (listener instanceof EditBox box && searchBox == null) {
                searchBox = box;
            } else if (listener instanceof WorldSelectionList list && worldList == null) {
                worldList = list;
            }
        }

        final WorldSelectionList targetList = worldList;
        Button importButton = Button.builder(
                MigrationUiText.DIRECT_IMPORT_BUTTON.text(),
                btn -> startImportFlow(Minecraft.getInstance(), targetList))
            .tooltip(Tooltip.create(MigrationUiText.DIRECT_IMPORT_TOOLTIP.text()))
            .build();

        HeaderBinding binding = new HeaderBinding(searchBox, importButton);
        BINDINGS.put(screen, binding);
        alignHeaderRow(screen, binding);
        event.addListener(importButton);
    }

    private static void onScreenRenderPre(ScreenEvent.Render.Pre event) {
        if (!(event.getScreen() instanceof SelectWorldScreen screen)) {
            return;
        }
        HeaderBinding binding = BINDINGS.get(screen);
        if (binding != null) {
            alignHeaderRow(screen, binding);
        }
    }

    private static void alignHeaderRow(SelectWorldScreen screen, HeaderBinding binding) {
        Font font = Minecraft.getInstance().font;
        Button importButton = binding.importButton();
        EditBox searchBox = binding.searchBox();
        int margin = 8;
        int gap = 6;
        int naturalButtonWidth = Math.max(96, Math.min(132, font.width(importButton.getMessage()) + 16));
        int availableWidth = Math.max(160, screen.width - 2 * margin);
        int buttonWidth = Math.min(naturalButtonWidth, Math.max(76, availableWidth / 2));

        if (searchBox != null && !hasOtherRowSibling(screen, searchBox, importButton)) {
            int searchWidth = Math.min(200, Math.max(80, availableWidth - buttonWidth - gap));
            int totalWidth = searchWidth + gap + buttonWidth;
            int startX = Math.max(margin, (screen.width - totalWidth) / 2);
            if (searchBox.getX() != startX || searchBox.getWidth() != searchWidth) {
                searchBox.setX(startX);
                searchBox.setWidth(searchWidth);
            }
            int buttonX = startX + searchWidth + gap;
            int buttonY = searchBox.getY();
            if (importButton.getX() != buttonX || importButton.getY() != buttonY || importButton.getWidth() != buttonWidth) {
                importButton.setPosition(buttonX, buttonY);
                importButton.setWidth(buttonWidth);
            }
            return;
        }

        int fallbackY = searchBox != null ? searchBox.getY() : 21;
        int fallbackX = Math.max(margin, screen.width - buttonWidth - margin);
        if (importButton.getX() != fallbackX || importButton.getY() != fallbackY || importButton.getWidth() != buttonWidth) {
            importButton.setPosition(fallbackX, fallbackY);
            importButton.setWidth(buttonWidth);
        }
    }

    private static boolean hasOtherRowSibling(SelectWorldScreen screen, EditBox searchBox, Button importButton) {
        int rowTop = searchBox.getY();
        int rowBottom = rowTop + searchBox.getHeight();
        for (GuiEventListener child : screen.children()) {
            if (child == searchBox || child == importButton) {
                continue;
            }
            if (child instanceof AbstractWidget widget) {
                int top = widget.getY();
                int bottom = top + widget.getHeight();
                if (bottom > rowTop && top < rowBottom) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void startImportFlow(Minecraft minecraft, @Nullable WorldSelectionList worldList) {
        if (!manualImportEnabled() || !IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }

        try {
            Runnable returnToWorldList = worldList != null
                ? worldList::returnToScreen
                : () -> minecraft.setScreen(new SelectWorldScreen(new TitleScreen()));

            DirectWorldImportScreen statusScreen = new DirectWorldImportScreen(returnToWorldList);
            minecraft.setScreen(statusScreen);

            String pickerTitle = MigrationUiText.DIRECT_IMPORT_PICKER_TITLE.text().getString();
            Path initialDirectory = defaultPickerDirectory(minecraft);
            Path savesDir = minecraft.getLevelSource().getBaseDir().toAbsolutePath().normalize();
            FolderPicker activePicker = folderPicker;

            Thread.ofPlatform()
                .daemon(true)
                .name("ReSource direct world import")
                .start(() -> runImportBackground(minecraft, statusScreen, returnToWorldList, activePicker,
                    pickerTitle, initialDirectory, savesDir));
        } catch (Throwable failure) {
            IN_PROGRESS.set(false);
            throw failure;
        }
    }

    private static void runImportBackground(
        Minecraft minecraft,
        DirectWorldImportScreen statusScreen,
        Runnable returnToWorldList,
        FolderPicker activePicker,
        String pickerTitle,
        @Nullable Path initialDirectory,
        Path savesDir
    ) {
        String selectedName = "";
        try {
            Path picked = activePicker.pickFolder(pickerTitle, initialDirectory);
            if (picked == null) {
                IN_PROGRESS.set(false);
                minecraft.execute(returnToWorldList);
                return;
            }

            Path selectedWorld = picked.toAbsolutePath().normalize();
            selectedName = selectedWorld.getFileName() != null
                ? selectedWorld.getFileName().toString()
                : selectedWorld.toString();

            final String displayWorld = selectedName;
            minecraft.execute(() -> statusScreen.transitionToImporting(displayWorld));

            if (!Files.isDirectory(selectedWorld)) {
                throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_NOT_FOLDER.text().getString());
            }

            Path sourceInstance = DirectWorldImport.sourceInstance(selectedWorld);
            if (sourceInstance == null) {
                throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_NO_INSTANCE.text().getString());
            }

            Files.createDirectories(savesDir);

            Path destinationWorld = chooseDestination(savesDir, selectedWorld);
            Path importedWorld = DirectWorldImport.importWorld(sourceInstance, selectedWorld, destinationWorld,
                statusScreen::updateProgress);
            if (importedWorld == null) {
                throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_DESTINATION.text().getString());
            }

            Path normalizedImported = importedWorld.toAbsolutePath().normalize();
            if (normalizedImported.getParent() == null
                    || !normalizedImported.getParent().equals(savesDir)
                    || normalizedImported.getFileName() == null
                    || Files.isSymbolicLink(normalizedImported)
                    || !Files.isDirectory(normalizedImported, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_DESTINATION.text().getString());
            }

            String levelId = normalizedImported.getFileName().toString();
            IN_PROGRESS.set(false);
            minecraft.execute(() -> minecraft.createWorldOpenFlows().openWorld(levelId, returnToWorldList));
        } catch (Throwable failure) {
            LOGGER.warn("ReSource direct world import failed for '{}': {}", selectedName, failure.getMessage(), failure);
            String detail = failure.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = failure.getClass().getSimpleName();
            }
            final String failedWorld = selectedName;
            final String failedDetail = detail;
            IN_PROGRESS.set(false);
            minecraft.execute(() -> {
                statusScreen.transitionToFailed(failedWorld, failedDetail);
                if (minecraft.screen != statusScreen) {
                    minecraft.setScreen(statusScreen);
                }
            });
        }
    }

    /**
     * Returns an existing matching import target in {@code savesDir} if {@code sourceWorld} was already
     * imported under the active profile, otherwise picks a deterministic, portable, non-colliding folder.
     * Never overwrites an unrelated world.
     */
    public static Path chooseDestination(Path savesDir, Path sourceWorld) throws IOException {
        Path normalizedSaves = savesDir.toAbsolutePath().normalize();
        Path normalizedSource = sourceWorld.toAbsolutePath().normalize();

        List<Path> existingEntries = new ArrayList<>();
        Set<String> existingLower = new HashSet<>();
        if (Files.isDirectory(normalizedSaves)) {
            try (var stream = Files.list(normalizedSaves)) {
                stream.forEach(entry -> {
                    if (entry.getFileName() != null) {
                        existingEntries.add(entry);
                        existingLower.add(entry.getFileName().toString().toLowerCase(Locale.ROOT));
                    }
                });
            }
        }

        existingEntries.sort(Comparator.comparing(entry -> entry.getFileName().toString()));
        for (Path entry : existingEntries) {
            String name = entry.getFileName().toString();
            if (name.startsWith(".") || Files.isSymbolicLink(entry) || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            if (DirectWorldImport.matchesImport(normalizedSource, entry)) {
                return entry.toAbsolutePath().normalize();
            }
        }

        String rawName = normalizedSource.getFileName() != null ? normalizedSource.getFileName().toString() : "";
        String baseName = sanitizeWorldFolderName(rawName);

        for (int attempt = 1; attempt <= MAX_COLLISION_ATTEMPTS; attempt++) {
            String candidateName = attempt == 1 ? baseName : baseName + "_" + attempt;
            if (existingLower.contains(candidateName.toLowerCase(Locale.ROOT))) {
                continue;
            }
            Path candidate = normalizedSaves.resolve(candidateName).normalize();
            if (!normalizedSaves.equals(candidate.getParent())) {
                throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_DESTINATION.text().getString());
            }
            if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                return candidate;
            }
        }
        throw new IOException(MigrationUiText.DIRECT_IMPORT_ERROR_DESTINATION.text().getString());
    }

    static String sanitizeWorldFolderName(String rawName) {
        String cleaned = rawName == null ? "" : rawName.trim();
        StringBuilder withoutControls = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (!Character.isISOControl(c)) {
                withoutControls.append(c);
            }
        }
        cleaned = FileUtil.sanitizeName(withoutControls.toString()).trim();
        while (cleaned.startsWith(".") || cleaned.startsWith(" ")) {
            cleaned = cleaned.substring(1);
        }
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty() || cleaned.replace("_", "").isEmpty()) {
            cleaned = FALLBACK_WORLD_NAME;
        }
        if (cleaned.length() > MAX_BASE_NAME_LENGTH) {
            cleaned = cleaned.substring(0, MAX_BASE_NAME_LENGTH).trim();
            if (cleaned.isEmpty()) {
                cleaned = FALLBACK_WORLD_NAME;
            }
        }
        if (!FileUtil.isPathPartPortable(cleaned)) {
            cleaned = "_" + cleaned + "_";
        }
        return cleaned;
    }

    private static @Nullable Path defaultPickerDirectory(Minecraft minecraft) {
        Path gameDir = minecraft.gameDirectory.toPath().toAbsolutePath().normalize();
        Path parent = gameDir.getParent();
        if (parent != null && Files.isDirectory(parent)) {
            return parent;
        }
        return Files.isDirectory(gameDir) ? gameDir : null;
    }

    private static @Nullable Path openNativeFolderPicker(String title, @Nullable Path initialDirectory) {
        String safeTitle = sanitizeDialogTitle(title);
        String defaultPath = "";
        if (initialDirectory != null && Files.isDirectory(initialDirectory)) {
            String rawPath = initialDirectory.toAbsolutePath().normalize().toString();
            if (isSafeDialogPath(rawPath)) {
                defaultPath = rawPath.endsWith(File.separator) ? rawPath : rawPath + File.separator;
            }
        }
        String chosen = TinyFileDialogs.tinyfd_selectFolderDialog(safeTitle, defaultPath);
        if (chosen == null || chosen.isBlank()) {
            return null;
        }
        return Path.of(chosen.trim()).toAbsolutePath().normalize();
    }

    private static boolean isSafeDialogPath(String rawPath) {
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (isShellMetaChar(c) || (c == '\\' && File.separatorChar != '\\')) {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeDialogTitle(String title) {
        if (title == null || title.isBlank()) {
            return "Select world folder";
        }
        StringBuilder out = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (isShellMetaChar(c) || c == '\\') {
                continue;
            }
            out.append(c);
        }
        String result = out.toString().trim();
        return result.isEmpty() ? "Select world folder" : result;
    }

    private static boolean isShellMetaChar(char c) {
        return c == '"' || c == '\'' || c == '`' || c == '$'
            || c == ';' || c == '|' || c == '&' || c == '<' || c == '>'
            || c == '(' || c == ')' || c == '!' || c == '%'
            || Character.isISOControl(c);
    }
}
