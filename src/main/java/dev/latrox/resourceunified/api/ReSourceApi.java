package dev.latrox.resourceunified.api;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.ComponentGuard;
import dev.latrox.resourceunified.pack.PackConfig;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import dev.latrox.resourceunified.pack.SelectionResolver;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Public, stable Java API for querying ReSource's active material unification state,
 * canonical items, and live ore-generation metadata from other mods or scripts (e.g. KubeJS).
 *
 * <p>All methods are thread-safe and side-safe (callable on both dedicated servers and clients).
 */
@NullMarked
public final class ReSourceApi {
    public static final String MOD_ID = ReSource.ID;
    public static final int API_VERSION = 1;

    private static final TagKey<Item> EXTERNALLY_MANAGED = TagKey.create(
        Registries.ITEM, Identifier.fromNamespaceAndPath(MOD_ID, "externally_managed_materials"));

    private ReSourceApi() {}

    /**
     * Read-only summary of a naturally generating unified ore in a dimension.
     *
     * @param oreBlock     block ID of the generated ore
     * @param dropItem     primary drop item ID for this ore
     * @param dimension    dimension identifier (e.g. {@code minecraft:overworld})
     * @param minY         inclusive minimum generation Y level
     * @param maxY         inclusive maximum generation Y level
     * @param distribution placement distribution shape label (e.g. {@code trapezoid}, {@code uniform})
     * @param summary      human-readable generation summary
     */
    public record OreGenerationInfo(
        Identifier oreBlock,
        Identifier dropItem,
        Identifier dimension,
        int minY,
        int maxY,
        String distribution,
        String summary
    ) {
        public OreGenerationInfo {
            Objects.requireNonNull(oreBlock, "oreBlock");
            Objects.requireNonNull(dropItem, "dropItem");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(distribution, "distribution");
            Objects.requireNonNull(summary, "summary");
        }
    }

    /**
     * Returns the locally loaded ReSource pack profile identifier (e.g. {@code "default"} or custom profile ID).
     * On a multiplayer client with {@code require_client_config_match: false}, this reflects the local startup config.
     */
    public static String activeProfileId() {
        return PackConfig.active().profileId();
    }

    /** Returns {@code true} if the namespace is protected from unification ({@code minecraft} or configured {@code protected_mods}). */
    public static boolean isProtectedNamespace(@Nullable String namespace) {
        return PackConfig.isProtectedNamespace(namespace);
    }

    /**
     * Returns {@code true} when an external companion/modpack manages unification via
     * {@code #resourceunified:externally_managed_materials}. Returns {@code false} if tags are not yet bound.
     */
    public static boolean isExternallyManaged() {
        try {
            return BuiltInRegistries.ITEM.get(EXTERNALLY_MANAGED).isPresent();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    private static boolean isClientDist() {
        try {
            return FMLEnvironment.getDist().isClient();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    /**
     * Returns an unmodifiable snapshot of active {@code sourceItemId -> canonicalItemId} replacements.
     * Uses the live server resolution when a server is running, falling back to the synced client state.
     */
    public static Map<Identifier, Identifier> activeReplacements() {
        if (ServerLifecycleHooks.getCurrentServer() != null) {
            return PackGameplayHooks.clientReplacements();
        }
        return isClientDist() ? OreAvailability.clientReplacements() : Map.of();
    }

    /** Returns an unmodifiable set of active {@code resourceunified:*} material form IDs. */
    public static Set<Identifier> activeForms() {
        if (ServerLifecycleHooks.getCurrentServer() != null) {
            return PackGameplayHooks.activeForms();
        }
        return isClientDist() ? OreAvailability.clientActiveForms() : Set.of();
    }

    /** Returns {@code true} if {@code itemId} is currently replaced by a different canonical item. */
    public static boolean isReplaced(Identifier itemId) {
        Objects.requireNonNull(itemId, "itemId");
        Identifier target = activeReplacements().get(itemId);
        return target != null && !target.equals(itemId);
    }

    /** Returns the canonical item ID for {@code itemId}, or {@code itemId} itself when not replaced. */
    public static Identifier canonicalItemId(Identifier itemId) {
        Objects.requireNonNull(itemId, "itemId");
        return activeReplacements().getOrDefault(itemId, itemId);
    }

    /** Returns the canonical {@link Item} for {@code item}, or {@code item} itself when not replaced. */
    public static Item canonicalItem(Item item) {
        Objects.requireNonNull(item, "item");
        Identifier sourceId = BuiltInRegistries.ITEM.getKey(item);
        Identifier targetId = canonicalItemId(sourceId);
        if (targetId.equals(sourceId)) {
            return item;
        }
        return BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(item);
    }

    /**
     * Safely converts {@code stack} to its canonical item when component compatibility permits.
     * Always returns a copy; stacks with incompatible or disallowed components are returned unchanged.
     * On remote multiplayer clients without a local server, component checks use local default rules.
     */
    public static ItemStack resolveCanonical(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        Identifier sourceId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (ServerLifecycleHooks.getCurrentServer() != null) {
            SelectionResolver.ResolutionSnapshot snap = PackGameplayHooks.currentResolution();
            // Match activeReplacements() precedence: recipe > loot > pickup > inventory.
            SelectionResolver.ReplacementTarget target = snap.recipeReplacements().get(sourceId);
            if (target == null) target = snap.lootReplacements().get(sourceId);
            if (target == null) target = snap.pickupReplacements().get(sourceId);
            if (target == null) target = snap.inventoryReplacements().get(sourceId);

            if (target != null && !target.targetId().equals(sourceId)) {
                Item dst = BuiltInRegistries.ITEM.get(target.targetId()).map(Holder.Reference::value).orElse(null);
                if (dst != null && ComponentGuard.checkStackCompatibility(
                        stack, dst, target.allowedStackComponents(), target.ignoredPrototypeComponents()).allowed()) {
                    return ComponentGuard.convertStack(stack, dst);
                }
                return stack.copy();
            }
        }
        Identifier targetId = activeReplacements().get(sourceId);
        if (targetId == null || targetId.equals(sourceId)) {
            return stack.copy();
        }
        Item dst = BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(null);
        if (dst == null) {
            return stack.copy();
        }
        PackConfig.Defaults defaults = PackConfig.active().defaults();
        if (ComponentGuard.checkStackCompatibility(
                stack, dst, defaults.allowedStackComponents(), defaults.ignoredPrototypeComponents()).allowed()) {
            return ComponentGuard.convertStack(stack, dst);
        }
        return stack.copy();
    }

    /**
     * Returns cached live ore-generation entries for unified ores across active dimensions
     * (empty when worldgen is externally managed). Safe to call from any thread.
     */
    public static List<OreGenerationInfo> activeOreGeneration() {
        List<NativeOrePlacements.OreGenEntry> entries = List.of();
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null && server.isSameThread()) {
            entries = OreAvailability.serverWorldgenEntries(server);
        } else if (isClientDist()) {
            entries = OreAvailability.clientWorldgenEntries();
            if (entries.isEmpty() && server != null) {
                entries = OreAvailability.cachedServerWorldgenEntries(server);
            }
        } else if (server != null) {
            entries = OreAvailability.cachedServerWorldgenEntries(server);
        }
        if (entries.isEmpty()) {
            return List.of();
        }
        return entries.stream()
            .map(e -> new OreGenerationInfo(
                e.oreBlock(), e.dropItem(), e.dimension(), e.minY(), e.maxY(), e.distribution(), e.summary()))
            .toList();
    }
}
