package dev.latrox.resourceunified.migration.ui;

import dev.latrox.resourceunified.migration.MigrationProgress;
import java.util.function.BiConsumer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** English also supplies the fallback for messages sent by a dedicated server. */
public enum MigrationUiText {
    SETUP("gui.resourceunified.migration.title", "Set up ReSource"),
    REMOVAL("gui.resourceunified.migration.remove.title", "Remove ReSource"),
    WORLD("gui.resourceunified.migration.world", "World: %s"),
    INSTALL_BODY("gui.resourceunified.migration.install.body", "Use ReSource for matching ores, raw materials and ingots already in this world."),
    REMOVE_BODY("gui.resourceunified.migration.remove.body", "Convert stored ReSource materials back to items and blocks from the installed mods."),
    SAVE_LOCAL("gui.resourceunified.migration.save.local", "Minecraft will save and close this world. ReSource will back it up before making changes."),
    SAVE_SERVER("gui.resourceunified.migration.save.server", "The server will save the world and stop for all players. ReSource will back it up before making changes."),
    NO_SOURCES("gui.resourceunified.migration.empty", "The installed mods have no matching materials to unify. You can keep playing."),
    BUTTON_INSTALL("gui.resourceunified.migration.button.install", "Unify materials"),
    BUTTON_REMOVE("gui.resourceunified.migration.button.remove", "Prepare removal"),
    LATER("gui.resourceunified.migration.button.later", "Later"),
    CLOSE("gui.resourceunified.migration.button.close", "Close"),
    REOPEN("gui.resourceunified.migration.reopen", "Open this menu again with /resourceunified migrate ui."),
    STARTING("gui.resourceunified.migration.working", "Saving world…"),
    RULES_ERROR("gui.resourceunified.migration.rules_error", "ReSource could not read the material rules."),
    SERVER_STOPPING("gui.resourceunified.migration.stopping", "ReSource is saving and closing the world to convert its materials."),
    WAIT_PREVIEW("gui.resourceunified.migration.wait_preview", "Wait for the material preview to finish, then try again."),
    ALREADY_STARTED("gui.resourceunified.migration.already_started", "The world conversion is already scheduled."),
    ACTION_REFUSED("gui.resourceunified.migration.start_refused", "The change could not start. Check the message in chat."),
    FEEDBACK_DENIED("gui.resourceunified.migration.feedback.denied", "Only the world owner or a server operator can change stored materials."),
    CMD_PLAYER_ONLY("command.resourceunified.migration.ui.player_only", "Open this menu as a player in the world."),
    CMD_NO_CHANNEL("command.resourceunified.migration.ui.no_channel", "Install the same ReSource version on the client and the server to open this menu."),
    RESULT("gui.resourceunified.migration.result.title", "World conversion"),
    INSTALLED("gui.resourceunified.migration.result.installed", "Materials unified"),
    REMOVED("gui.resourceunified.migration.result.removed", "Ready to remove ReSource"),
    PLAY("gui.resourceunified.migration.result.play", "Reopen the world with ReSource installed to continue playing."),
    RETIRED("gui.resourceunified.migration.result.retired", "Remove %s from your profile. Then reopen this world with ReSource."),
    UNINSTALL("gui.resourceunified.migration.result.uninstall", "You can now remove ReSource and reopen this world with the original material mods."),
    REFUSED("gui.resourceunified.migration.result.refused", "ReSource could not complete the change. Keep it installed and check the reported cause."),
    RECOVER("gui.resourceunified.migration.result.recover", "Keep ReSource installed and restart the world to finish recovery."),
    RESTORED("gui.resourceunified.migration.result.restored", "The backup was restored. Reopen this world with the mods you used before the change."),
    SERVER_RESULT("gui.resourceunified.migration.result.server", "Check the server log for the result."),
    UNCONFIRMED("gui.resourceunified.migration.result.unconfirmed", "Keep ReSource installed and check the latest result before reopening the world."),
    REMOVE_STATUS("gui.resourceunified.migration.result.server_remove", "Remove ReSource only after the server reports READY remove."),
    RECEIPT("gui.resourceunified.migration.result.receipt", "Result file: .resourceunified-migrations/%s/last-result.txt"),
    DIRECT_IMPORT_BUTTON("gui.resourceunified.direct_import.button", "Import world"),
    DIRECT_IMPORT_TOOLTIP("gui.resourceunified.direct_import.tooltip", "Copy a stopped world from another instance and open it here."),
    DIRECT_IMPORT_PICKER_TITLE("gui.resourceunified.direct_import.picker_title", "Select world folder to import"),
    AUTO_UPDATE_TITLE("gui.resourceunified.auto_update.title", "Updating world"),
    AUTO_UPDATE_BODY("gui.resourceunified.auto_update.body", "ReSource is backing up your world and updating stored materials. On large worlds this one-time migration can take several minutes \u2014 please do not close the game."),
    AUTO_UPDATE_FAILED_TITLE("gui.resourceunified.auto_update.failed.title", "Could not update this world"),
    PROGRESS_STAGE_PREPARING("gui.resourceunified.progress.preparing", "Checking world data\u2026"),
    PROGRESS_STAGE_BACKING_UP("gui.resourceunified.progress.backing_up", "Creating verified backup\u2026"),
    PROGRESS_STAGE_VERIFYING_BACKUP("gui.resourceunified.progress.verifying_backup", "Verifying backup\u2026"),
    PROGRESS_STAGE_STAGING("gui.resourceunified.progress.staging", "Preparing working copy\u2026"),
    PROGRESS_STAGE_CONVERTING("gui.resourceunified.progress.converting", "Updating regions and saved data\u2026"),
    PROGRESS_STAGE_RELIGHTING("gui.resourceunified.progress.relighting", "Updating neighbor lighting\u2026"),
    PROGRESS_STAGE_FINALIZING("gui.resourceunified.progress.finalizing", "Verifying updated world\u2026"),
    PROGRESS_STAGE_INSTALLING("gui.resourceunified.progress.installing", "Applying changes\u2026"),
    DIRECT_IMPORT_TITLE("gui.resourceunified.direct_import.title", "Import world"),
    DIRECT_IMPORT_PICKING("gui.resourceunified.direct_import.picking", "Choose a stopped world folder from another instance in the system dialog."),
    DIRECT_IMPORT_IMPORTING("gui.resourceunified.direct_import.importing", "Copying and updating the selected world in this instance. On large worlds this one-time migration can take several minutes \u2014 please do not close the game."),
    DIRECT_IMPORT_FAILED_TITLE("gui.resourceunified.direct_import.failed.title", "World import failed"),
    DIRECT_IMPORT_FAILED_BODY("gui.resourceunified.direct_import.failed.body", "ReSource could not import the selected world. The original world was left unchanged."),
    DIRECT_IMPORT_ERROR_NOT_FOLDER("gui.resourceunified.direct_import.error.not_folder", "The selected path is not a readable world folder."),
    DIRECT_IMPORT_ERROR_NO_INSTANCE("gui.resourceunified.direct_import.error.no_instance", "The selected folder does not belong to a supported source instance."),
    DIRECT_IMPORT_ERROR_DESTINATION("gui.resourceunified.direct_import.error.destination", "Could not prepare a safe destination folder in this instance's saves directory.");

    private final String key;
    private final String english;

    MigrationUiText(String key, String english) {
        this.key = key;
        this.english = english;
    }

    public MutableComponent text(Object... args) {
        return Component.translatableWithFallback(key, english, args);
    }

    public static MutableComponent stageLabel(MigrationProgress.Stage stage) {
        return switch (stage) {
            case PREPARING -> PROGRESS_STAGE_PREPARING.text();
            case BACKING_UP -> PROGRESS_STAGE_BACKING_UP.text();
            case VERIFYING_BACKUP -> PROGRESS_STAGE_VERIFYING_BACKUP.text();
            case STAGING -> PROGRESS_STAGE_STAGING.text();
            case CONVERTING -> PROGRESS_STAGE_CONVERTING.text();
            case RELIGHTING -> PROGRESS_STAGE_RELIGHTING.text();
            case FINALIZING -> PROGRESS_STAGE_FINALIZING.text();
            case INSTALLING -> PROGRESS_STAGE_INSTALLING.text();
        };
    }

    public static void addEnglish(BiConsumer<String, String> add) {
        for (var entry : values()) add.accept(entry.key, entry.english);
    }
}
