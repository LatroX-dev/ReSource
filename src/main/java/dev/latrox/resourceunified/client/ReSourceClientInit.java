package dev.latrox.resourceunified.client;

import dev.latrox.resourceunified.compat.emi.MaterialVisibility;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Client-only entrypoint helpers kept isolated from {@link dev.latrox.resourceunified.ReSource}
 * so dedicated servers never resolve client screen classes.
 */
public final class ReSourceClientInit {
    private ReSourceClientInit() {}

    public static void register(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class,
            (modContainer, parent) -> new ReSourceConfigScreen(parent));
        if (ModList.get().isLoaded("emi")) {
            MaterialVisibility.registerClientHooks();
        }
    }
}
