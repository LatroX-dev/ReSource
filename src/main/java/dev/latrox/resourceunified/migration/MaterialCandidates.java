package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.PackConfig;
import dev.latrox.resourceunified.pack.MaterialFamilies;
import dev.latrox.resourceunified.pack.MaterialTagPolicy;
import dev.latrox.resourceunified.pack.SelectionResolver;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.neoforged.neoforge.common.conditions.ICondition;
import org.jspecify.annotations.Nullable;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/** Matches actual tagged forms and explicit aliases. A path alone never establishes equivalence. */
public final class MaterialCandidates {
    static final TagKey<Item> EXTERNALLY_MANAGED = TagKey.create(Registries.ITEM, local("externally_managed_materials"));
    private static final Map<String, String> FORMS = Map.ofEntries(
        Map.entry("raw_materials", "raw"), Map.entry("storage_blocks", "block"),
        Map.entry("ingots", "ingot"), Map.entry("gems", "gem"), Map.entry("nuggets", "nugget"),
        Map.entry("dusts", "dust"), Map.entry("small_dusts", "small_dust"), Map.entry("tiny_dusts", "tiny_dust"),
        Map.entry("plates", "plate"), Map.entry("gears", "gear"), Map.entry("rods", "rod"),
        Map.entry("wires", "wire"), Map.entry("screws", "screw"), Map.entry("pellets", "pellet"),
        Map.entry("clumps", "clump"), Map.entry("crystals", "crystal"), Map.entry("shards", "shard"),
        Map.entry("dirty_dusts", "dirty_dust"), Map.entry("fragments", "fragment"), Map.entry("ores", "ore"));
    // A mod's own processing tag distinguishes (for example) a machine clump from a
    // different mod's clump of the same element. More than one ReSource form is ambiguous.
    private static final Map<String, List<String>> PROCESSING = Map.of(
        "clumps", List.of("clump", "processing_clump"), "small_clumps", List.of("small_processing_clump"),
        "crystals", List.of("crystal"), "shards", List.of("shard"), "dirty_dusts", List.of("dirty_dust"),
        "enriched", List.of("enriched"), "gems", List.of("gem", "processing_gem"),
        "clusters", List.of("arcane_cluster"));
    /**
     * Items whose tag stoichiometry differs from the standard 1:1 ratio of their common tag
     * (e.g. Ender IO powdered ender pearl yields 9 per pearl instead of 1 per pearl) and must
     * never be automatically merged with 1:1 counterparts.
     */
    private static final Set<Identifier> NON_STANDARD_RATIO_ITEMS = Set.of(
        Identifier.fromNamespaceAndPath("enderio", "powdered_ender_pearl"));
    private boolean isProtected(Identifier id) {
        return config.isProtectedMod(id.getNamespace());
    }
    private final Registry<Item> items;
    private final Registry<Block> blocks;
    private final PackConfig config;
    private final Map<Identifier, Set<Identifier>> itemTags = new HashMap<>();
    private final Map<Identifier, Set<Identifier>> blockTags = new HashMap<>();
    private final Map<Identifier, Set<Identifier>> explicitOres = new HashMap<>();
    private final Map<String, Set<Identifier>> canonicalTags = new HashMap<>();
    private final Map<Identifier, PackConfig.SelectionRule> rules = new HashMap<>();
    private final Map<Identifier, Set<Identifier>> selectedSources = new HashMap<>();
    private final Map<Identifier, SelectionResolver.RuleOutcome> selections = new HashMap<>();
    private final Map<Identifier, Set<Identifier>> claims = new HashMap<>();
    private final Set<Identifier> externalOwner = new HashSet<>();
    private final Set<Identifier> vanillaTagForms = new HashSet<>();
    private final Map<Identifier, Identifier> preferredOwner = new HashMap<>();

    private final Set<Identifier> managedForms = new HashSet<>();
    private final SelectionResolver.RegistryView view;

    private MaterialCandidates(Registry<Item> items, Registry<Block> blocks, PackConfig config,
                               SelectionResolver.RegistryView view) {
        this.items = items;
        this.blocks = blocks;
        this.config = config;
        this.view = view;
    }

    static WorldMappings discover(MinecraftServer server, WorldMappings history,
                                  Set<String> retiring, boolean remove) throws IOException {
        var config = ReSource.packConfig();
        var view = SelectionResolver.liveView(null);
        var scan = new MaterialCandidates(server.registryAccess().lookupOrThrow(Registries.ITEM),
            server.registryAccess().lookupOrThrow(Registries.BLOCK), config, view);
        scan.scan(SelectionResolver.resolve(config, view), null);
        return scan.finish(history, retiring, remove);
    }

    /** A ReSource registration is a possible representative, never another supplier. */
    public record ActiveForms(Map<Identifier, Identifier> replacements, Set<Identifier> active) {}

    public static ActiveForms automaticForms(SelectionResolver.ResolutionSnapshot explicit,
            SelectionResolver.RegistryView view, ICondition.@Nullable IContext context) {
        var declared = TagKey.create(Registries.ITEM, local("active_material_forms"));
        boolean managed = context == null ? BuiltInRegistries.ITEM.get(EXTERNALLY_MANAGED).isPresent()
                                          : context.isTagLoaded(EXTERNALLY_MANAGED);
        ActiveForms forms;
        if (managed && (context == null ? BuiltInRegistries.ITEM.get(declared).isPresent() : context.isTagLoaded(declared))) {
            var active = customForms(explicit.config());
            active.addAll(view.tagItems(declared.location()));
            forms = new ActiveForms(Map.of(), Set.copyOf(active));
        } else {
            var scan = new MaterialCandidates(BuiltInRegistries.ITEM, BuiltInRegistries.BLOCK, explicit.config(), view);
            try {
                scan.scan(explicit, context);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
            forms = scan.automatic(managed, MaterialFamilies.primaryOwners(null, context));
        }
        if (explicit.outcomes().isEmpty()) return forms;
        var active = new HashSet<>(forms.active());
        for (var rule : explicit.config().selections()) {
            var target = explicit.outcomes().get(rule.ruleKey()).resolvedTarget();
            var own = rule.defaultResourceUnifiedId();
            if (own != null) active.remove(own);
            if (target != null && target.getNamespace().equals(ReSource.ID)) active.add(target);
        }
        return new ActiveForms(forms.replacements(), Set.copyOf(active));
    }

    private static HashSet<Identifier> customForms(PackConfig config) {
        var active = new HashSet<Identifier>();
        for (var material : config.materials())
            for (var form : material.forms()) active.add(local(form.registryPath(material.id())));
        return active;
    }

    private ActiveForms automatic(boolean managed, Map<String, Set<String>> primaryOwners) {
        var groups = new HashMap<Identifier, List<Identifier>>();
        claims.forEach((source, targets) -> {
            if (targets.size() == 1) groups.computeIfAbsent(targets.iterator().next(), id -> new ArrayList<>()).add(source);
        });
        var retained = itemTags.getOrDefault(local("retained_forms"), Set.of());
        var declared = itemTags.get(local("active_material_forms"));
        var result = new HashMap<Identifier, Identifier>();
        var active = customForms(config);
        var customSet = Set.copyOf(active);
        if (declared != null) active.addAll(declared);
        // Keep a saved material when its only source was retired and is no longer installed.
        for (var target : retained) {
            var family = MaterialFamilies.family(target);
            if (declared == null && (family == null || !primaryOwners.containsKey(family)) && !groups.containsKey(target))
                active.add(target);
        }

        var singleOrePaths = config.unifySingleProviderOres()
            ? NativeOrePlacements.oreBlockPaths() : Set.<String>of();
        groups.forEach((target, sources) -> {
            if (customSet.contains(target)) return;
            String family = MaterialFamilies.family(target);
            Set<String> owners = family == null ? Set.of() : primaryOwners.getOrDefault(family, Set.of());
            // Different grades from one provider are not proof that the forms are interchangeable.
            if (sources.stream().map(Identifier::getNamespace).distinct().count() != sources.size()) return;
            var choice = automaticChoice(target, sources, owners, singleOrePaths,
                vanillaTagForms.contains(target), config);
            if (choice == null) return;
            Identifier destination = choice.destination();
            if (!choice.unify()) {
                // A legacy copy can return to its owner without merging any other sources.
                if (!managed && !managedForms.contains(target)) result.put(target, destination);
                return;
            }
            if (declared == null && target.equals(destination) && !externalOwner.contains(target)) active.add(target);
            if (managed || managedForms.contains(target)) return;
            if (!target.equals(destination)) result.put(target, destination);
            for (var source : sources)
                if (!source.equals(destination) && !isProtected(source)) result.put(source, destination);
        });
        return new ActiveForms(Map.copyOf(result), Set.copyOf(active));
    }

    record Ownership(Identifier destination, boolean unify) {}

    /** Gameplay and world conversion must agree on both the owner and whether to merge suppliers. */
    static @Nullable Ownership automaticChoice(Identifier target, List<Identifier> sources,
            Set<String> owners, Set<String> singleOrePaths, boolean vanillaTag, PackConfig config) {
        if (sources.isEmpty() || config.unificationMode() == PackConfig.UnificationMode.EXPLICIT_ONLY) return null;
        boolean singleOre = singleOrePaths.contains(target.getPath())
            && MaterialFamilies.isUnifiableOreFamily(owners, config);
        boolean sharedForm = !vanillaTag && isSharedDerivedForm(target, sources, config);
        if (!singleOre && !sharedForm && (!MaterialFamilies.isShared(owners, config)
                || (target.getPath().endsWith("_ingot") && sources.size() == 1))) {
            var nativeSources = sources.stream().filter(s -> owners.contains(s.getNamespace())).toList();
            if (nativeSources.size() == 1) return new Ownership(nativeSources.getFirst(), false);
            return sources.size() == 1 ? new Ownership(sources.getFirst(), false) : null;
        }
        for (var preference : config.defaults().supplierPreference()) {
            if (target.getNamespace().equals(preference.raw()) || target.equals(preference.explicitItemId())) break;
            var match = sources.stream().filter(s -> preference.isExplicitItem()
                ? s.equals(preference.explicitItemId()) : s.getNamespace().equals(preference.namespace())).findFirst();
            if (match.isPresent()) return new Ownership(match.get(), true);
        }
        return new Ownership(target, true);
    }

    private void scan(SelectionResolver.ResolutionSnapshot resolution, ICondition.@Nullable IContext context) throws IOException {
        readTags(items, itemTags, context);
        readTags(blocks, blockTags, context);
        for (var entry : blockTags.entrySet()) {
            Identifier key = entry.getKey();
            if (key.getNamespace().equals(ReSource.ID) && key.getPath().startsWith("ore_replacements/")) {
                Identifier target = local(key.getPath().substring("ore_replacements/".length()));
                for (Identifier source : entry.getValue()) {
                    explicitOres.computeIfAbsent(source, x -> new HashSet<>()).add(target);
                }
            }
        }
        // A pack may advertise the canonical supplier for a common material tag. If two
        // packs disagree, no forward substitution is safe.
        for (var entry : itemTags.entrySet()) {
            if (entry.getKey().getPath().startsWith("canonical/")) {
                canonicalTags.computeIfAbsent(entry.getKey().getPath().substring("canonical/".length()),
                    x -> new HashSet<>()).addAll(entry.getValue());
            }
        }
        if (!resolution.fatalErrors().isEmpty()) {
            throw new IOException("Cannot resolve pack material policy: " + String.join(", ", resolution.fatalErrors()));
        }
        for (var rule : config.selections()) {
            var outcome = resolution.outcomes().get(rule.ruleKey());
            Identifier target = rule.defaultResourceUnifiedId();
            if (target == null) {
                // A custom form has no generated registry path. Its ReSource candidate must be explicit.
                target = rule.candidates().get(ReSource.ID);
                if (target == null && outcome.resolvedTarget() != null
                        && outcome.resolvedTarget().getNamespace().equals(ReSource.ID)) target = outcome.resolvedTarget();
            }
            if (target == null || !target.getNamespace().equals(ReSource.ID) || !items.containsKey(target)) continue;
            if (rules.put(target, rule) != null) throw new IOException("Multiple pack migration rules claim " + target);
            selectedSources.put(target, Set.copyOf(outcome.sourceItems()));
            if (!target.equals(outcome.resolvedTarget())) externalOwner.add(target);
            selections.put(target, outcome);
            for (Identifier source : outcome.sourceItems()) {
                // A custom tag together with an explicit rule establishes material identity.
                // On an ore-family tag, the form still has to match the actual host.
                if (rule.knownForm() != null && rule.knownForm().isOre() && !explicitOreOrHost(source, target, rule.material())) continue;
                if (!explicitCandidate(rule, source)
                        && !matchesForm(source.getPath(), rule.material(), rule.formKey())) continue;
                add(source, target);
            }
        }
        for (var key : union(itemTags.keySet(), blockTags.keySet())) {
            if (!key.getNamespace().equals("c")) {
                collectProcessing(key);
                continue;
            }
            String[] parts = key.getPath().split("/", -1);
            if (parts.length != 2 || !FORMS.containsKey(parts[0]) || parts[1].isEmpty()) continue;
            String material = parts[1];
            String form = FORMS.get(parts[0]);
            var members = union(itemTags.getOrDefault(key, Set.of()), blockTags.getOrDefault(key, Set.of()));
            for (Identifier target : members) {
                if (!target.getNamespace().equals(ReSource.ID)) continue;
                boolean ore = form.equals("ore");
                if (ore) {
                    // The common tag names the family even for explicitly mapped deposits with a special host or yield.
                    if (!isOreOf(target.getPath(), material)) continue;
                } else {
                    if (!canonicalForm(target.getPath(), material, form)) continue;
                }
                var owners = canonicalTags.get(key.getPath());
                if (owners != null) managedForms.add(target);
                if (owners != null && !ore && (owners.size() != 1 || !owners.contains(target))) {
                    externalOwner.add(target);
                    if (owners.size() == 1) preferredOwner.put(target, owners.iterator().next());
                }
                boolean hasVanillaMember = !ore && members.stream().anyMatch(m -> "minecraft".equals(m.getNamespace()));
                if (hasVanillaMember) {
                    vanillaTagForms.add(target);
                }
                for (Identifier source : members) {
                    if (source.getNamespace().equals(ReSource.ID)) continue;
                    if (!ore && NON_STANDARD_RATIO_ITEMS.contains(source)) continue;
                    if (ore ? !explicitOreOrHost(source, target, material)
                            : !matchesForm(source.getPath(), material, form)
                              && !(Set.of("ingot", "raw", "gem").contains(form)
                                   && MaterialFamilies.compatibleTaggedName(source, material))) continue;
                    add(source, target, true);
                }
            }
        }
        explicitOres.forEach((source, targets) -> {
            if (targets.size() != 1) return;
            Identifier target = targets.iterator().next();
            for (var entry : blockTags.entrySet()) {
                String path = entry.getKey().getPath();
                if (entry.getKey().getNamespace().equals("c") && path.startsWith("ores/") && entry.getValue().contains(target)) {
                    String material = path.substring("ores/".length());
                    if (isOreOf(target.getPath(), material) && !explicitOreOrHost(source, target, material)) return;
                }
            }
            add(source, target);
        });
    }

    private void collectProcessing(Identifier key) {
        String[] parts = key.getPath().split("/", -1);
        if (parts.length != 2 || !PROCESSING.containsKey(parts[0])) return;
        String material = parts[1];
        var members = itemTags.getOrDefault(key, Set.of());
        var targets = members.stream().filter(id -> id.getNamespace().equals(ReSource.ID)
            && PROCESSING.get(parts[0]).stream().anyMatch(form -> canonicalForm(id.getPath(), material, form))).toList();
        if (targets.size() != 1) return;
        if (canonicalTags.containsKey(key.getPath())) managedForms.add(targets.getFirst());
        String form = switch (parts[0]) {
            case "clumps" -> "clump";
            case "small_clumps" -> "small_clump";
            case "gems" -> "gem";
            case "clusters" -> "cluster";
            default -> PROCESSING.get(parts[0]).getFirst();
        };
        for (Identifier source : members) {
            if (source.getNamespace().equals(key.getNamespace()) && matchesForm(source.getPath(), material, form)) {
                add(source, targets.getFirst(), true);
            }
        }
    }

    private static boolean canonicalForm(String path, String material, String form) {
        return form.equals("raw") ? path.equals("raw_" + material) : path.equals(material + "_" + form);
    }

    private static <T> void readTags(Registry<T> registry, Map<Identifier, Set<Identifier>> out,
                                     ICondition.@Nullable IContext context) {
        var tags = context != null && context.registries() instanceof HolderLookup.Provider lookups
            ? lookups.lookupOrThrow(registry.key()).listTags() : registry.getTags();
        for (HolderSet.Named<T> tag : tags.toList()) {
            Identifier key = tag.key().location();
            if (key.getNamespace().equals(ReSource.ID) && key.getPath().startsWith(MaterialTagPolicy.EVIDENCE_PREFIX)) {
                String path = key.getPath().substring(MaterialTagPolicy.EVIDENCE_PREFIX.length());
                int split = path.indexOf('/');
                if (split < 1) continue;
                var origin = Identifier.tryBuild(path.substring(0, split), path.substring(split + 1));
                if (origin != null) {
                    var ids = out.computeIfAbsent(origin, ignored -> new HashSet<>());
                    Iterable<Holder<T>> values = context == null ? tag : context.getTag(tag.key());
                    for (var holder : values) {
                        var id = registry.getKey(holder.value());
                        if (id.getNamespace().equals(ReSource.ID)) ids.add(id);
                    }
                }
                continue;
            }
            // The common material families, host/protection tags, and pack owner declarations
            // are sufficient. Avoid copying unrelated large registry tags from modpacks.
            String path = key.getPath();
            int slash = path.indexOf('/');
            String category = slash < 0 ? "" : path.substring(0, slash);
            if (!(key.getNamespace().equals("c") && (FORMS.containsKey(category) || category.equals("ores_in_ground")))
                    && !PROCESSING.containsKey(category)
                    && !(key.getNamespace().equals(ReSource.ID)
                        && (path.startsWith("ore_replacements/") || path.startsWith("ore_sources/")
                            || path.equals("preserve_native_ores") || path.equals("preserve_native_materials")
                            || path.equals("retained_forms") || path.equals("active_material_forms")))
                    && !path.startsWith("canonical/")) continue;
            var ids = new HashSet<Identifier>();
            Iterable<Holder<T>> contents = context == null ? tag : context.getTag(tag.key());
            for (Holder<T> member : contents) ids.add(registry.getKey(member.value()));
            out.computeIfAbsent(key, ignored -> new HashSet<>()).addAll(ids);
        }
    }

    private static boolean explicitCandidate(PackConfig.SelectionRule rule, Identifier id) {
        return rule.extraItems().contains(id) || rule.candidates().containsValue(id)
            || rule.supplierPreference().stream().anyMatch(spec -> id.equals(spec.explicitItemId()));
    }

    private boolean explicitOreOrHost(Identifier source, Identifier target, String material) {
        // An arbitrary ore alias cannot qualify or redirect a protected original. Only
        // a real common material tag and independently matching host allow it on removal.
        var explicit = isProtected(source) ? null : explicitOres.get(source);
        if (explicit != null && (explicit.size() != 1 || !explicit.contains(target))) return false;
        String targetHost = oreHost(target.getPath(), material);
        String sourceHost = oreHost(source.getPath(), material);
        if (targetHost == null || (sourceHost == null ? explicit == null : !targetHost.equals(sourceHost))) return false;
        return hostTagsAllow(source, targetHost);
    }

    private boolean hostTagsAllow(Identifier source, String targetHost) {
        for (String host : List.of("stone", "deepslate", "netherrack", "end_stone")) {
            Identifier tag = Identifier.fromNamespaceAndPath("c", "ores_in_ground/" + host);
            if (!targetHost.equals(host) && (blockTags.getOrDefault(tag, Set.of()).contains(source)
                    || itemTags.getOrDefault(tag, Set.of()).contains(source))) return false;
        }
        return true;
    }

    private static boolean isOreOf(String name, String material) {
        return oreHost(name, material) != null;
    }

    public static String oreHost(String name, String material) {
        if (name.equals(material + "_ore") || name.equals("ore_" + material)) return "stone";
        for (String host : List.of("deepslate", "stone", "nether", "netherrack", "end", "end_stone", "moon", "other")) {
            if (name.equals(host + "_" + material + "_ore") || name.equals(material + "_" + host + "_ore")
                    || name.equals(host + "_ore_" + material) || name.equals("ore_" + material + "_" + host)
                    || (host.equals("moon") && name.equals("moon_stone_" + material + "_ore"))) {
                return switch (host) {
                    case "nether" -> "netherrack";
                    case "end" -> "end_stone";
                    default -> host;
                };
            }
        }
        return null;
    }

    public static boolean matchesForm(String name, String material, String form) {
        if (form.endsWith("ore")) return isOreOf(name, material);
        if (form.equals("raw_block")) return matchesForm(name, "raw_" + material, "block");
        if (name.equals(material + "_" + form) || name.equals(form + "_" + material)) return true;
        return switch (form) {
            case "raw" -> name.equals(material + "_raw_ore");
            case "block" -> name.equals(material) || (material.startsWith("raw_")
                && name.equals(material.substring(4) + "_raw_block"));
            case "gem" -> name.equals(material) || name.equals(material + "_crystal");
            case "dust" -> name.equals(material)
                || name.equals("powdered_" + material)
                || name.equals(material + "_powder")
                || name.equals("powder_" + material)
                || (material.equals("lapis") && (name.equals("lapis_lazuli_dust")
                    || name.equals("dust_lapis_lazuli")
                    || name.equals("powdered_lapis_lazuli")
                    || name.equals("lapis_lazuli_powder")))
                || (material.equals("wood") && (name.equals("sawdust") || name.equals("saw_dust")));
            case "plate" -> name.equals(material + "_sheet");
            case "small_clump" -> name.equals("small_" + material + "_clump");
            default -> false;
        };
    }

    /**
     * Returns whether a non-ore derived form has at least two independent unprotected,
     * non-vanilla provider mods among {@code sources} and no vanilla ({@code minecraft:}) item.
     */
    public static boolean isSharedDerivedForm(Identifier target, Collection<Identifier> sources, PackConfig config) {
        return isSharedDerivedForm(target, sources, config, Set.of());
    }

    public static boolean isSharedDerivedForm(Identifier target, Collection<Identifier> sources,
                                              PackConfig config, Set<String> retiring) {
        if (MaterialFamilies.isOreForm(target)) {
            return false;
        }
        Set<String> providers = new HashSet<>();
        for (Identifier source : sources) {
            String ns = source.getNamespace();
            if ("minecraft".equals(ns)) {
                return false;
            }
            if (NON_STANDARD_RATIO_ITEMS.contains(source)
                    || MaterialFamilies.isIgnoredProvider(ns)
                    || config.isProtectedMod(ns)
                    || retiring.contains(ns)) {
                continue;
            }
            providers.add(ns);
        }
        return providers.size() >= 2;
    }

    /**
     * Finds non-ore {@code resourceunified:*} derived forms that are shared across at least two
     * independent unprotected non-vanilla provider mods in pending {@code c:} material tags.
     */
    public static Set<Identifier> sharedDerivedTagTargets(ICondition.IContext context, Registry<Item> items,
                                                          PackConfig config) {
        Set<Identifier> preserved = new HashSet<>();
        var preserveTag = TagKey.create(Registries.ITEM, local("preserve_native_materials"));
        for (var holder : context.getTag(preserveTag)) {
            preserved.add(items.getKey(holder.value()));
        }
        Set<Identifier> active = new HashSet<>();
        for (var entry : items.entrySet()) {
            Identifier target = entry.getKey().identifier();
            if (!target.getNamespace().equals(ReSource.ID) || MaterialFamilies.isOreForm(target)) {
                continue;
            }
            String path = target.getPath();
            for (var formEntry : FORMS.entrySet()) {
                String category = formEntry.getKey();
                String form = formEntry.getValue();
                if ("ore".equals(form)) continue;
                String material = extractCanonicalMaterial(path, form);
                if (material == null) continue;
                var tag = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", category + "/" + material));
                var members = context.getTag(tag);
                if (members.isEmpty()) continue;
                boolean containsTarget = false;
                boolean hasVanillaMember = false;
                List<Identifier> sources = new ArrayList<>();
                Set<String> seenNamespaces = new HashSet<>();
                boolean ambiguousProvider = false;
                for (var holder : members) {
                    Identifier member = items.getKey(holder.value());
                    if (member.equals(target)) {
                        containsTarget = true;
                        continue;
                    }
                    if ("minecraft".equals(member.getNamespace())) {
                        hasVanillaMember = true;
                        break;
                    }
                    if (member.getNamespace().equals(ReSource.ID) || preserved.contains(member)
                            || NON_STANDARD_RATIO_ITEMS.contains(member)) {
                        continue;
                    }
                    if (!matchesForm(member.getPath(), material, form)
                            && !(Set.of("ingot", "raw", "gem").contains(form)
                                 && MaterialFamilies.compatibleTaggedName(member, material))) {
                        continue;
                    }
                    if (!seenNamespaces.add(member.getNamespace())) {
                        ambiguousProvider = true;
                        break;
                    }
                    sources.add(member);
                }
                if (containsTarget && !hasVanillaMember && !ambiguousProvider
                        && isSharedDerivedForm(target, sources, config)) {
                    active.add(target);
                    break;
                }
            }
        }
        return active;
    }

    private static @Nullable String extractCanonicalMaterial(String path, String form) {
        if ("raw".equals(form)) {
            return path.startsWith("raw_") && path.length() > 4 ? path.substring(4) : null;
        }
        String suffix = "_" + form;
        return path.endsWith(suffix) && path.length() > suffix.length()
            ? path.substring(0, path.length() - suffix.length()) : null;
    }

    private void add(Identifier source, Identifier target) {
        add(source, target, false);
    }

    private void add(Identifier source, Identifier target, boolean verifiedTag) {
        if (source.getNamespace().equals(ReSource.ID) || !target.getNamespace().equals(ReSource.ID)) return;
        if (isProtected(source) && !verifiedTag) return;
        var rule = rules.get(target);
        if (rule != null && (!selectedSources.get(target).contains(source) || rule.excludeItems().contains(target))) return;
        if (blockTags.getOrDefault(local("preserve_native_ores"), Set.of()).contains(source)
                || itemTags.getOrDefault(local("preserve_native_materials"), Set.of()).contains(source)) return;
        var explicit = explicitOres.get(source);
        if (!isProtected(source) && explicit != null
                && (explicit.size() != 1 || !explicit.contains(target))) return;
        var src = items.get(source);
        var dst = items.get(target);
        if (src.isEmpty() || dst.isEmpty()) return;
        Item a = src.get().value(), b = dst.get().value();
        if (a instanceof BlockItem || b instanceof BlockItem) {
            if (!(a instanceof BlockItem ab) || !(b instanceof BlockItem bb)
                    || !source.equals(blocks.getKey(ab.getBlock())) || !target.equals(blocks.getKey(bb.getBlock()))
                    || !compatibleBlock(ab.getBlock(), bb.getBlock())) return;
        }
        Set<Identifier> ignoredComponents = rule != null
            ? rule.ignoredPrototypeComponents()
            : config.defaults().ignoredPrototypeComponents();
        if (!view.checkPrototype(source, target, ignoredComponents).allowed()) return;
        claims.computeIfAbsent(source, x -> new HashSet<>()).add(target);
    }

    private static boolean compatibleBlock(Block source, Block target) {
        return !(source instanceof EntityBlock) && !(target instanceof EntityBlock)
            && !source.defaultBlockState().hasBlockEntity() && !target.defaultBlockState().hasBlockEntity()
            && stateShape(source.defaultBlockState()).equals(stateShape(target.defaultBlockState()));
    }

    private static Map<String, List<String>> stateShape(BlockState state) {
        var properties = new TreeMap<String, List<String>>();
        for (Property<?> property : state.getProperties()) properties.put(property.getName(), values(state, property));
        return properties;
    }

    private static <T extends Comparable<T>> List<String> values(BlockState state, Property<T> property) {
        var names = new ArrayList<String>();
        names.add(property.getName(state.getValue(property)));
        property.getPossibleValues().stream().map(property::getName).sorted().forEach(names::add);
        return names;
    }

    private WorldMappings finish(WorldMappings history, Set<String> retiring, boolean remove) {
        Map<Identifier, List<Identifier>> candidates = new HashMap<>();
        var previous = new HashMap<>(history.items());
        history.returnItems().forEach((target, source) -> previous.putIfAbsent(source, target));
        claims.forEach((source, targets) -> {
            if (targets.size() != 1) return;
            Identifier target = targets.iterator().next();
            String old = previous.get(source.toString());
            // A re-used supplier ID must not reinterpret a saved world as a different element.
            if (old == null || old.equals(target.toString())) {
                candidates.computeIfAbsent(target, x -> new ArrayList<>()).add(source);
            }
        });
        var forward = new TreeMap<String, String>();
        var returnItems = new TreeMap<String, String>();
        var forwardBlocks = new TreeMap<String, String>();
        var returnBlocks = new TreeMap<String, String>();
        var ownerItems = new TreeMap<String,String>();
        var ownerBlocks = new TreeMap<String,String>();
        var primary = MaterialFamilies.primaryOwners(null, null);
        var singleOrePaths = config.unifySingleProviderOres()
            ? NativeOrePlacements.oreBlockPaths() : Set.<String>of();
        var custom = customForms(config);
        boolean managed = items.get(EXTERNALLY_MANAGED).isPresent();
        candidates.forEach((target, sources) -> {
            var rule = rules.get(target);
            var perProvider = new HashMap<String, List<Identifier>>();
            sources.forEach(s -> perProvider.computeIfAbsent(s.getNamespace(), x -> new ArrayList<>()).add(s));
            var viable = new ArrayList<Identifier>();
            perProvider.forEach((namespace, ids) -> {
                if (ids.size() == 1) viable.add(ids.getFirst());
                else if (rule != null && ids.contains(rule.candidates().get(namespace))) {
                    viable.add(rule.candidates().get(namespace));
                }
            });
            if (viable.isEmpty()) return;
            String id = target.toString();
            boolean block = blocks.containsKey(target);
            List<PackConfig.SupplierSpec> pref = rule != null ? rule.supplierPreference() : config.defaults().supplierPreference();
            String old = block ? history.returnBlocks().getOrDefault(id, history.returnItems().get(id))
                               : history.returnItems().get(id);
            var selection = selections.get(target);
            Identifier preferred = selection != null ? selection.resolvedTarget() : preferredOwner.get(target);
            viable.sort(Comparator.comparing((Identifier s) -> !s.toString().equals(old))
                .thenComparing(s -> !s.equals(preferred))
                .thenComparingInt(s -> rank(pref, s))
                .thenComparing(this::isProtected).thenComparing(Identifier::toString));
            String winner = viable.getFirst().toString();
            returnItems.put(id, winner);
            if (block) returnBlocks.put(id, winner);
            var surviving = viable.stream().filter(s -> !retiring.contains(s.getNamespace())
                && !isProtected(s)).toList();
            // An ambiguous namespace is never evidence that another mod is the sole supplier.
            if (perProvider.size() != viable.size()) return;
            // Removal validates origins against currently compatible IDs even when automatic
            // conversion has since been switched off. History alone never adds a candidate.
            if (remove) {
                for (Identifier source : viable) {
                    if (isProtected(source)) continue;
                    String key = source.toString();
                    if (id.equals(history.items().get(key))) forward.put(key, id);
                    if (block && id.equals(history.blocks().get(key))) forwardBlocks.put(key, id);
                }
            }
            if (surviving.isEmpty()) return;
            String material = MaterialFamilies.family(target);
            var owners = new HashSet<>(material == null ? Set.<String>of() : primary.getOrDefault(material, Set.of()));
            owners.removeAll(retiring);
            boolean controlled = managed || managedForms.contains(target);
            Ownership choice;
            if (controlled || !retiring.isEmpty()) {
                // In a managed pack the active owner is supplied by its profile. Retirement must
                // instead consider only the providers that will still exist after the conversion.
                boolean shared = MaterialFamilies.isShared(owners, config)
                    || (!controlled && singleOrePaths.contains(target.getPath())
                        && MaterialFamilies.isUnifiableOreFamily(owners, config))
                    || (!vanillaTagForms.contains(target) && isSharedDerivedForm(target, viable, config, retiring));
                boolean solePreferred = surviving.size() == 1 && surviving.getFirst().equals(preferred);
                boolean automatic = selection != null || config.unificationMode() != PackConfig.UnificationMode.EXPLICIT_ONLY;
                if (!shared || solePreferred) {
                    if (!automatic && retiring.isEmpty()) return;
                    var nativeSources = surviving.size() == 1 || material == null ? surviving
                        : surviving.stream().filter(s -> owners.contains(s.getNamespace())).toList();
                    if (nativeSources.size() != 1) return;
                    choice = new Ownership(nativeSources.getFirst(), automatic && shared && !externalOwner.contains(target));
                } else {
                    if (!automatic || externalOwner.contains(target)) return;
                    choice = new Ownership(target, true);
                }
            } else if (selection != null) {
                // Only use a native destination after it passed the same host, state and prototype
                // checks as the other candidates. A keep-original outcome never implies a fallback.
                if (preferred == null || selection.activeMappedSources().isEmpty()) return;
                if (!preferred.equals(target) && (!surviving.contains(preferred)
                        || !selection.activeMappedSources().contains(target))) return;
                choice = new Ownership(preferred, true);
            } else {
                if (custom.contains(target) || config.defaults().uses().isEmpty()) return;
                choice = automaticChoice(target, surviving, owners, singleOrePaths, vanillaTagForms.contains(target), config);
                if (choice == null || (externalOwner.contains(target) && choice.unify())) return;
            }
            if (!choice.destination().equals(target)) {
                ownerItems.put(id, choice.destination().toString());
                if (block) ownerBlocks.put(id, choice.destination().toString());
            }
            if (!choice.unify()) return;
            for (Identifier source : viable) {
                if (isProtected(source)) continue;
                if (selection != null && !selection.activeMappedSources().contains(source)) continue;
                forward.put(source.toString(), id);
                if (block) forwardBlocks.put(source.toString(), id);
            }
        });
        // Only natural placement identifies a four-dust deposit. Existing provider stacks and
        // blocks keep the ordinary storage mapping. Both forms return to the original supplier.
        if (WorldMappings.SALT_STORAGE.equals(forwardBlocks.get(WorldMappings.NATIVE_SALT))) {
            returnItems.put(WorldMappings.SALT_DEPOSIT, WorldMappings.NATIVE_SALT);
            returnBlocks.put(WorldMappings.SALT_DEPOSIT, WorldMappings.NATIVE_SALT);
        }
        return new WorldMappings(forward, forwardBlocks, returnItems, returnBlocks, ownerItems, ownerBlocks);
    }

    private static int rank(List<PackConfig.SupplierSpec> preferences, Identifier id) {
        for (int i = 0; i < preferences.size(); i++) {
            var spec = preferences.get(i);
            if (spec.isExplicitItem() ? id.equals(spec.explicitItemId()) : id.getNamespace().equals(spec.namespace())) return i;
        }
        return Integer.MAX_VALUE;
    }

    private static Identifier local(String path) {
        return Identifier.fromNamespaceAndPath(ReSource.ID, path);
    }

    private static <T> Set<T> union(Collection<T> a, Collection<T> b) {
        var values = new HashSet<T>(a);
        values.addAll(b);
        return values;
    }
}
