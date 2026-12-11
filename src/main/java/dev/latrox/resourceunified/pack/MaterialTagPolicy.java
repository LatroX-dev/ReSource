package dev.latrox.resourceunified.pack;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.migration.MaterialCandidates;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.neoforged.neoforge.common.conditions.ICondition;

/** Remove inactive catalogue alternatives before tags drive recipe generation, machines or client displays. */
public final class MaterialTagPolicy {
    private static final Set<String> COMMON = Set.of("ores", "ores_in_ground", "raw_materials", "storage_blocks", "ingots",
        "gems", "nuggets", "plates", "dusts", "small_dusts", "tiny_dusts", "screws", "gears", "rods", "wires",
        "pellets", "clumps", "crystals", "shards", "dirty_dusts", "fragments");
    private static final Set<String> PROCESSING = Set.of("clumps", "small_clumps", "crystals", "shards", "dirty_dusts",
        "enriched", "clusters", "gems");
    public static final String EVIDENCE_PREFIX = "migration_evidence/";

    private MaterialTagPolicy() {}

    public static List<Registry.PendingTags<?>> project(List<Registry.PendingTags<?>> original, RegistryAccess layer) {
        var items = layer.lookup(Registries.ITEM);
        var blocks = layer.lookup(Registries.BLOCK);
        if (items.isEmpty() || blocks.isEmpty()) return original;
        Map<TagKey<?>, List<? extends Holder<?>>> contents = new HashMap<>();
        original.forEach(t -> contents.putAll(t.contents()));
        var context = new ICondition.IContext() {
            @Override public <T> boolean isTagLoaded(TagKey<T> tag) { return contents.containsKey(tag); }
            @Override @SuppressWarnings("unchecked")
            public <T> List<Holder<T>> getTag(TagKey<T> tag) { return (List<Holder<T>>)(List<?>)contents.getOrDefault(tag, List.of()); }
        };
        var declared = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, "active_material_forms"));
        var retained = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, "retained_forms"));
        var active = new HashSet<Identifier>();
        if (context.isTagLoaded(declared)) {
            context.getTag(declared).forEach(h -> active.add(items.get().getKey(h.value())));
        } else {
            var owners = MaterialFamilies.primaryOwners(null, context);
            var ingots = MaterialFamilies.ingotOwners(context);
            context.getTag(retained).forEach(h -> {
                var id = items.get().getKey(h.value());
                var family = MaterialFamilies.family(id);
                if (family == null || !owners.containsKey(family)) active.add(id);
            });
            if (ReSource.packConfig().unificationMode() != PackConfig.UnificationMode.EXPLICIT_ONLY) {
                var orePaths = ReSource.packConfig().unifySingleProviderOres()
                    ? NativeOrePlacements.oreBlockPaths() : Set.<String>of();
                for (var entry : items.get().entrySet()) {
                    var id = entry.getKey().identifier();
                    String family = MaterialFamilies.family(id);
                    if (family == null) continue;
                    var familyOwners = owners.getOrDefault(family, Set.of());
                    boolean singleOre = orePaths.contains(id.getPath())
                        && MaterialFamilies.isUnifiableOreFamily(familyOwners, ReSource.packConfig());
                    if (!singleOre && !MaterialFamilies.shared(familyOwners)) continue;
                    if (!singleOre && id.getPath().endsWith("_ingot") && ingots.getOrDefault(family, Set.of()).size() < 2) continue;
                    active.add(id);
                }
                active.addAll(MaterialCandidates.sharedDerivedTagTargets(context, items.get(), ReSource.packConfig()));
            }
        }
        // Pack-authored custom materials are independently declared additions.
        for (var material : ReSource.packConfig().materials())
            for (var form : material.forms()) active.add(Identifier.fromNamespaceAndPath(ReSource.ID, form.registryPath(material.id())));
        // A declared selector must be able to resolve all of its candidates from the pending tags.
        for (var rule : ReSource.packConfig().selections()) {
            if (rule.defaultResourceUnifiedId() != null) active.add(rule.defaultResourceUnifiedId());
            active.addAll(rule.candidates().values());
            active.addAll(rule.extraItems());
            if (rule.fallback() != null) active.add(rule.fallback());
            for (var pref : rule.supplierPreference()) {
                if (pref.isExplicitItem()) active.add(pref.explicitItemId());
            }
        }
        // A saved counterpart can still be mined and processed when its original supplier
        // is missing. This compatibility tag has no effect on worldgen or catalogue visibility.
        var recovered = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, "recoverable_ore_forms"));
        context.getTag(recovered).forEach(holder -> active.add(items.get().getKey(holder.value())));
        var result = new ArrayList<Registry.PendingTags<?>>(original.size());
        for (var tags : original) {
            if (tags.key() == Registries.ITEM) result.add(projectRegistry(items.get(), tags, active));
            else if (tags.key() == Registries.BLOCK) result.add(projectRegistry(blocks.get(), tags, active));
            else result.add(tags);
        }
        return List.copyOf(result);
    }

    @SuppressWarnings("unchecked") // Both callers match the registry key before passing its pending tags.
    private static <T> Registry.PendingTags<T> projectRegistry(Registry<T> registry, Registry.PendingTags<?> untyped,
                                                                Set<Identifier> active) {
        var tags = (Registry.PendingTags<T>) untyped;
        var projected = new HashMap<>(tags.contents());
        boolean changed = false;
        for (var entry : tags.contents().entrySet()) {
            var id = entry.getKey().location();
            if (id.getNamespace().equals(ReSource.ID)) continue;
            var path = id.getPath();
            int slash = path.indexOf('/');
            String category = slash < 0 ? path : path.substring(0, slash);
            if (!(id.getNamespace().equals("c") ? COMMON.contains(category) : PROCESSING.contains(category))) continue;
            var kept = new ArrayList<Holder<T>>();
            var inactive = new ArrayList<Holder<T>>();
            for (var holder : entry.getValue()) {
                var member = registry.getKey(holder.value());
                if (member.getNamespace().equals(ReSource.ID) && !active.contains(member)) inactive.add(holder);
                else kept.add(holder);
            }
            if (inactive.isEmpty()) continue;
            changed = true;
            projected.put(entry.getKey(), List.copyOf(kept));
            // An old saved ReSource stack still needs evidence of which original shared its tag.
            if (slash >= 0 && !kept.isEmpty()) {
                var evidence = Identifier.fromNamespaceAndPath(ReSource.ID, EVIDENCE_PREFIX + id.getNamespace() + "/" + path);
                projected.put(TagKey.create(registry.key(), evidence), List.copyOf(inactive));
            }
        }
        return changed ? registry.prepareTagReload(new TagLoader.LoadResult<>(registry.key(), projected)) : tags;
    }
}
