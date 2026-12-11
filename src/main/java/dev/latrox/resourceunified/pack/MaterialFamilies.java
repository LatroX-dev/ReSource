package dev.latrox.resourceunified.pack;

import dev.latrox.resourceunified.ReSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.common.conditions.ICondition;
import org.jspecify.annotations.Nullable;

/** Primary suppliers of a material, independent of its machine parts and of ReSource's own registry. */
public final class MaterialFamilies {
    private static final Set<String> IGNORED = Set.of(ReSource.ID, "jaopca", "almostunified");
    private static final Map<Identifier, String> FORMS = new HashMap<>();
    private static final Set<Identifier> ORE_FORMS = new HashSet<>();
    private static final List<String> FAMILIES;

    static {
        var names = new HashSet<String>();
        try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                MaterialFamilies.class.getResourceAsStream("/resourceunified/material_tags.tsv")), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                var fields = line.split("\\t");
                String material = fields[1].equals("storage_blocks") && fields[2].startsWith("raw_")
                    ? fields[2].substring(4) : fields[2];
                Identifier formId = Identifier.parse(fields[3]);
                FORMS.put(formId, material);
                if (fields[1].equals("ores")) {
                    ORE_FORMS.add(formId);
                }
                names.add(material);
            }
        } catch (IOException error) { throw new ExceptionInInitializerError(error); }
        FAMILIES = names.stream().sorted(Comparator.comparingInt(String::length).reversed().thenComparing(s -> s)).toList();
    }

    private MaterialFamilies() {}

    public static @Nullable String family(Identifier localForm) {
        if (!localForm.getNamespace().equals(ReSource.ID)) return null;
        String material = FORMS.get(localForm);
        if (material != null) return material;
        String path = localForm.getPath();
        // Check pack-declared custom materials first so e.g. "tin_alloy_ingot" is not misclassified under "tin".
        String customMatch = customMaterialFamily(path);
        if (customMatch != null) return customMatch;
        // The curated catalogue names derived forms after their material (e.g. charged_ender_ore_chunk).
        // Prefer the longest match so "ender" cannot claim "ender_steel".
        for (String name : FAMILIES)
            if (path.startsWith(name + "_")) return name;
        return null;
    }

    private static @Nullable String customMaterialFamily(String path) {
        String best = null;
        for (PackConfig.MaterialDeclaration decl : PackConfig.active().materials()) {
            for (MaterialForm form : decl.forms()) {
                if (form.registryPath(decl.id()).equals(path)) {
                    if (best == null || decl.id().length() > best.length()) {
                        best = decl.id();
                    }
                    break;
                }
            }
        }
        return best;
    }

    /** The caller can supply a pending (reload) context or a bound registry lookup. */
    public static Map<String, Set<String>> primaryOwners(HolderLookup.@Nullable Provider lookups,
                                                        ICondition.@Nullable IContext context) {
        var raw = new HashMap<String, Set<String>>();
        var refined = new HashMap<String, Set<String>>();
        collect(Registries.BLOCK, BuiltInRegistries.BLOCK, lookups, context, "ores", raw);
        collect(Registries.ITEM, BuiltInRegistries.ITEM, lookups, context, "raw_materials", raw);
        collect(Registries.ITEM, BuiltInRegistries.ITEM, lookups, context, "ingots", refined);
        collect(Registries.ITEM, BuiltInRegistries.ITEM, lookups, context, "gems", refined);
        return mergePrimaryOwners(raw, refined);
    }

    static Map<String, Set<String>> mergePrimaryOwners(Map<String, Set<String>> raw,
                                                       Map<String, Set<String>> refined) {
        var merged = new HashMap<String, Set<String>>();
        refined.forEach((family, owners) -> merged.computeIfAbsent(family, ignored -> new HashSet<>()).addAll(owners));
        raw.forEach((family, owners) -> merged.computeIfAbsent(family, ignored -> new HashSet<>()).addAll(owners));
        var result = new HashMap<String, Set<String>>(merged.size());
        merged.forEach((family, owners) -> result.put(family, Set.copyOf(owners)));
        return Map.copyOf(result);
    }

    public static boolean isOreForm(Identifier localForm) {
        if (!localForm.getNamespace().equals(ReSource.ID)) return false;
        if (ORE_FORMS.contains(localForm)) return true;
        return localForm.getPath().endsWith("_ore");
    }

    public static boolean isIgnoredProvider(String namespace) {
        return IGNORED.contains(namespace);
    }

    static Map<String, Set<String>> ingotOwners(ICondition.IContext context) {
        var owners = new HashMap<String, Set<String>>();
        collect(Registries.ITEM, BuiltInRegistries.ITEM, null, context, "ingots", owners);
        return owners;
    }

    public static Set<String> shared(HolderLookup.@Nullable Provider lookups, ICondition.@Nullable IContext context) {
        var found = new HashSet<String>();
        primaryOwners(lookups, context).forEach((material, owners) -> {
            if (shared(owners)) found.add(material);
        });
        return Set.copyOf(found);
    }

    public static boolean shared(Set<String> providers) {
        return isShared(providers, ReSource.packConfig());
    }

    public static boolean isShared(Set<String> providers, PackConfig config) {
        if (providers.size() <= 1) return false;
        for (String provider : providers) {
            if (config.isProtectedMod(provider)) return false;
        }
        return true;
    }

    /**
     * Returns whether an ore family should unify to ReSource ore blocks.
     * By default only multi-provider families unify; when {@code unify_single_provider_ores}
     * is enabled in {@code pack.json}, compatible non-protected single-provider ores unify too.
     */
    public static boolean isUnifiableOreFamily(Set<String> providers, PackConfig config) {
        if (providers.isEmpty()) return false;
        if (!config.unifySingleProviderOres() && providers.size() <= 1) return false;
        for (String provider : providers) {
            if (config.isProtectedMod(provider)) return false;
        }
        return true;
    }

    public static Set<String> unifiableOreFamilies(HolderLookup.@Nullable Provider lookups,
                                                   ICondition.@Nullable IContext context) {
        var config = ReSource.packConfig();
        if (!config.unifySingleProviderOres()) {
            return shared(lookups, context);
        }
        var found = new HashSet<String>();
        primaryOwners(lookups, context).forEach((material, owners) -> {
            if (isUnifiableOreFamily(owners, config)) found.add(material);
        });
        return Set.copyOf(found);
    }

    private static <T> void collect(ResourceKey<Registry<T>> key, Registry<T> registry,
            HolderLookup.@Nullable Provider lookups, ICondition.@Nullable IContext context, String category,
            Map<String, Set<String>> result) {
        var lookup = lookups == null ? registry : lookups.lookupOrThrow(key);
        var memberships = new HashMap<Identifier, Set<String>>();
        for (String material : FAMILIES) {
            var tag = TagKey.create(key, Identifier.fromNamespaceAndPath("c", category + "/" + material));
            Iterable<Holder<T>> members = context == null ? lookup.get(tag).map(HolderSet.Named::contents).orElse(List.of())
                : context.getTag(tag);
            for (var holder : members) {
                var id = registry.getKey(holder.value());
                if (!ignoredProvider(id.getNamespace()))
                    memberships.computeIfAbsent(id, ignored -> new HashSet<>()).add(material);
            }
        }
        memberships.forEach((id, materials) -> {
            for (String material : materials) {
                if (matchesPrimary(id.getPath(), material, category) ||
                        materials.size() == 1 && compatibleTaggedName(id, material))
                    result.computeIfAbsent(material, ignored -> new HashSet<>()).add(id.getNamespace());
            }
        });
    }

    /** A unique material tag can identify a differently named native item. A known conflicting form wins over a broad tag. */
    public static boolean compatibleTaggedName(Identifier id, String material) {
        String known = FORMS.get(Identifier.fromNamespaceAndPath(ReSource.ID, id.getPath()));
        return known == null || known.equals(material);
    }

    private static final List<String> DEDUP_ITEM_TAG_CATEGORIES = List.of(
        "ingots", "storage_blocks", "raw_materials", "nuggets", "dusts", "tiny_dusts", "small_dusts",
        "gems", "plates", "gears", "rods", "wires", "ores");

    /** Returns all registered items belonging to standard {@code c:} material category tags. */
    public static Set<Identifier> standardMaterialTagOutputs(ICondition.@Nullable IContext context) {
        var result = new HashSet<Identifier>();
        for (String category : DEDUP_ITEM_TAG_CATEGORIES) {
            var tag = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", category));
            Iterable<Holder<Item>> members = context == null
                ? BuiltInRegistries.ITEM.get(tag).map(HolderSet.Named::contents).orElse(List.of())
                : context.getTag(tag);
            for (var holder : members) {
                holder.unwrapKey().ifPresent(rk -> result.add(rk.identifier()));
            }
        }
        var coalsTag = TagKey.create(Registries.ITEM, Identifier.withDefaultNamespace("coals"));
        Iterable<Holder<Item>> coals = context == null
            ? BuiltInRegistries.ITEM.get(coalsTag).map(HolderSet.Named::contents).orElse(List.of())
            : context.getTag(coalsTag);
        for (var holder : coals) {
            holder.unwrapKey().ifPresent(rk -> result.add(rk.identifier()));
        }
        return result;
    }

    static boolean ignoredProvider(String ns) { return IGNORED.contains(ns); }

    static boolean matchesPrimary(String path, String family, String category) {
        if (category.equals("ores")) return path.equals(family + "_ore") || path.equals("ore_" + family)
            || path.endsWith("_" + family + "_ore") || path.endsWith("_ore_" + family);
        if (path.equals(family)) return true;
        String kind = switch (category) { case "ingots" -> "ingot"; case "gems" -> "gem"; default -> "raw"; };
        return path.equals(kind + "_" + family) || path.equals(family + "_" + kind)
            || path.equals(kind + "/" + family) || path.equals(category + "/" + family)
            || kind.equals("gem") && path.equals(family + "_crystal")
            || kind.equals("raw") && path.equals(family + "_raw_ore");
    }
}
