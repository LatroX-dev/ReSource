package dev.latrox.resourceunified;

import com.google.common.collect.MapMaker;
import dev.latrox.resourceunified.pack.MaterialFamilies;
import dev.latrox.resourceunified.pack.PackConfig;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.ReplaceBlockConfiguration;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.event.TagsUpdatedEvent;

/** Changes only the output states of the supplying mod's ore placement. */
public final class NativeOrePlacements {
    private static final Set<String> VEINS = Set.of("minecraft:ore", "minecraft:scattered_ore",
        "minecraft:replace_single_block", "mekanism:ore", "mekanism:ore_retrogen");
    private static final Identifier RESOURCE_NODE = Identifier.parse("oritech:resource_node");
    private static final Set<String> DISKS = Set.of("minecraft:disk", "mekanism:disk");
    private static final Map<String, Set<String>> ORES = readOreFamilies();
    private static final Set<Identifier> CONFIG_SWITCHES = Set.of(Identifier.parse("mekanism:disableable"),
        Identifier.parse("occultism:config_enabled"));

    private NativeOrePlacements() {}

    /** Registered ore forms that can preserve a matching material and host from a saved chunk. */
    public static Set<String> oreBlockPaths() {
        var result = new HashSet<String>();
        ORES.values().forEach(result::addAll);
        result.add("salt_deposit");
        ReSource.customMaterials().entries().stream().filter(entry -> entry.form().isOre())
            .forEach(entry -> result.add(entry.path()));
        return Set.copyOf(result);
    }

    private static Map<String, Set<String>> readOreFamilies() {
        var result = new HashMap<String, Set<String>>();
        try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                NativeOrePlacements.class.getResourceAsStream("/resourceunified/material_tags.tsv")), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                String[] fields = line.split("\t");
                if (fields[0].equals("block") && fields[1].equals("ores")) {
                    result.computeIfAbsent(fields[2], k -> new HashSet<>()).add(Identifier.parse(fields[3]).getPath());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (var family : ReSource.ORES) {
            var forms = result.computeIfAbsent(family.id(), k -> new HashSet<>());
            forms.add(family.stone().getId().getPath());
            forms.add(family.deepslate().getId().getPath());
        }
        return Map.copyOf(result);
    }

    private static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String text(JsonObject obj, String key) {
        var value = obj == null ? null : obj.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static String idText(JsonObject obj, String key) {
        String value = text(obj, key);
        return value.isEmpty() || value.indexOf(':') >= 0 ? value : "minecraft:" + value;
    }

    private static void visitOutputs(JsonObject feature, BiConsumer<JsonObject, JsonObject> visit) {
        String type = idText(feature, "type");
        var config = object(feature.get("config"));
        if (config == null) return;
        if (VEINS.contains(type) && config.has("targets") && config.get("targets").isJsonArray()) {
            for (var entry : config.getAsJsonArray("targets")) {
                var target = object(entry);
                if (target == null) continue;
                var state = object(target.get("state"));
                if (state != null) visit.accept(state, object(target.get("target")));
            }
        } else if (DISKS.contains(type)) {
            var provider = object(config.get("state_provider"));
            String kind = idText(provider, "type");
            if (provider != null && (kind.isEmpty() || kind.equals("minecraft:simple_state_provider"))) {
                var state = object(provider.get("state"));
                if (state != null) visit.accept(state, null);
            }
        }
    }

    private static String hostPrefix(JsonObject predicate) {
        return switch (idText(predicate, "predicate_type")) {
            case "minecraft:tag_match" -> switch (idText(predicate, "tag")) {
                case "minecraft:stone_ore_replaceables" -> "";
                case "minecraft:deepslate_ore_replaceables" -> "deepslate_";
                case "minecraft:base_stone_nether" -> "nether_";
                case "minecraft:end_stones", "c:end_stones" -> "end_";
                case "stellaris:moon_stone_ore_replaceables" -> "moon_";
                default -> null;
            };
            case "minecraft:block_match" -> switch (idText(predicate, "block")) {
                case "minecraft:stone" -> "";
                case "minecraft:deepslate" -> "deepslate_";
                case "minecraft:netherrack" -> "nether_";
                case "minecraft:end_stone" -> "end_";
                case "stellaris:moon_stone", "stellaris:moon_deepslate" -> "moon_";
                case "alltheores:ancient_stone" -> "other_";
                default -> null;
            };
            default -> null;
        };
    }

    // The registry holds the canonical feature. During natural terrain generation the same
    // generator runs with its original config so later decorations can read the original ores.
    public record NativePlacement(ConfiguredFeature<?, ?> source, OreOutputs outputs) {}
    private record Choice(JsonObject json, JsonObject predicate, BlockState target) {}
    private record HostChoice(Predicate<BlockState> matches, BlockState target) {}

    public static final class OreOutputs {
        private final Map<BlockState, BlockState> fixed;
        private final Map<BlockState, List<HostChoice>> byHost;
        private final Map<Identifier, Set<Identifier>> allowed;
        private final boolean allowAuxiliary;
        private final boolean nativeOnly;

        public OreOutputs() {
            fixed = new IdentityHashMap<>();
            byHost = new IdentityHashMap<>();
            allowed = Map.of();
            allowAuxiliary = true;
            nativeOnly = false;
        }

        private OreOutputs(OreOutputs base, List<Output> declared, Set<Output> selected, boolean allowAuxiliary) {
            this.fixed = base.fixed;
            this.byHost = base.byHost;
            this.allowAuxiliary = allowAuxiliary;
            this.nativeOnly = base == generic;
            allowed = new HashMap<>();
            for (var output : declared) {
                var ids = allowed.computeIfAbsent(output.source(), ignored -> new HashSet<>());
                if (selected.contains(output)) ids.add(output.visible());
            }
        }

        boolean filtered() {
            return !allowed.isEmpty();
        }

        /** Only mixed-output features need a write filter. Resolve the host exactly as in deferred projection. */
        public boolean accepts(BlockState source, BlockState previous) {
            var id = BuiltInRegistries.BLOCK.getKey(source.getBlock());
            var selected = allowed.get(id);
            if (selected == null) return allowAuxiliary;
            if (selected.isEmpty()) return false;
            // Custom boulders expose the native output only, with generic projection applied later.
            var mapped = nativeOnly ? null : target(source, previous);
            return selected.contains(mapped == null ? id : BuiltInRegistries.BLOCK.getKey(mapped.getBlock()));
        }

        public BlockState target(BlockState source, BlockState oldHost) {
            var target = fixed.get(source);
            if (target != null) return target;
            var choices = byHost.get(source);
            if (choices == null) return null;
            for (var choice : choices) {
                if (choice.matches().test(oldHost)) {
                    if (target != null && target != choice.target()) return null;
                    target = choice.target();
                }
            }
            return target == source ? null : target;
        }

        private boolean isEmpty() {
            return fixed.isEmpty() && byHost.isEmpty();
        }
    }

    private record Ground(String prefix, String oreTag, Predicate<BlockState> matches) {}
    private static final TagKey<Block> END_STONES = TagKey.create(Registries.BLOCK, Identifier.parse("minecraft:end_stones"));
    private static final TagKey<Block> COMMON_END_STONES = TagKey.create(Registries.BLOCK, Identifier.parse("c:end_stones"));
    private static final TagKey<Block> MOON_STONE = TagKey.create(Registries.BLOCK, Identifier.parse("stellaris:moon_stone_ore_replaceables"));
    private static final Identifier ANCIENT_STONE = Identifier.parse("alltheores:ancient_stone");
    private static final List<Ground> GROUNDS = List.of(
        new Ground("", "stone", state -> state.is(BlockTags.STONE_ORE_REPLACEABLES)),
        new Ground("deepslate_", "deepslate", state -> state.is(BlockTags.DEEPSLATE_ORE_REPLACEABLES)),
        new Ground("nether_", "netherrack", state -> state.is(BlockTags.BASE_STONE_NETHER)),
        new Ground("end_", "end_stone", state -> state.is(Blocks.END_STONE) || state.is(END_STONES) || state.is(COMMON_END_STONES)),
        new Ground("moon_", "moon_stone", state -> state.is(MOON_STONE)),
        new Ground("other_", "ancient_stone", state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).equals(ANCIENT_STONE)));
    private static volatile OreOutputs generic = new OreOutputs();

    /** A custom generator can write its ore directly, with no ore output exposed in its codec. */
    public static void onServerTags(TagsUpdatedEvent.ServerDataLoad event) {
        WorldgenConfig.reloadFromConfigDir(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get().resolve("logs"));
        if (ReSource.packConfig().unificationMode() == PackConfig.UnificationMode.EXPLICIT_ONLY) {
            generic = new OreOutputs();
            return;
        }
        var lookup = event.getRegistries();
        Map<Block, Set<String>> materials = new IdentityHashMap<>();
        Map<Block, Set<String>> explicit = new IdentityHashMap<>();
        var targets = new HashSet<String>();
        targets.add("salt_block");
        ORES.forEach((family, variants) -> {
            targets.addAll(variants);
            Identifier tag = Identifier.fromNamespaceAndPath("c", "ores/" + family);
            taggedBlocks(lookup, tag).forEach(block -> materials.computeIfAbsent(block, k -> new HashSet<>()).add(family));
            lookup.lookupOrThrow(Registries.ITEM).get(TagKey.create(Registries.ITEM, tag)).stream()
                .flatMap(HolderSet::stream).map(Holder::value).filter(BlockItem.class::isInstance)
                .map(item -> ((BlockItem) item).getBlock())
                .forEach(block -> materials.computeIfAbsent(block, k -> new HashSet<>()).add(family));
        });
        for (String target : targets) {
            var id = Identifier.fromNamespaceAndPath(ReSource.ID, "ore_replacements/" + target);
            taggedBlocks(lookup, id).forEach(block -> explicit.computeIfAbsent(block, k -> new HashSet<>()).add(target));
        }
        var shared = MaterialFamilies.unifiableOreFamilies(lookup, null);
        var blocks = new HashSet<>(materials.keySet());
        blocks.addAll(explicit.keySet());
        var preserve = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(ReSource.ID, "preserve_native_ores"));
        var result = new OreOutputs();
        for (Block block : blocks) {
            String namespace = BuiltInRegistries.BLOCK.getKey(block).getNamespace();
            var state = block.defaultBlockState();
            if (PackConfig.isProtectedNamespace(namespace) || namespace.equals(ReSource.ID)
                    || state.is(preserve) || block instanceof EntityBlock || !state.getProperties().isEmpty()) continue;
            var pinned = explicit.get(block);
            if (pinned != null) {
                if (pinned.size() == 1 && sharedTarget(pinned.iterator().next(), shared)) result.fixed.put(state, targetState(naturalTarget(BuiltInRegistries.BLOCK.getKey(block), pinned.iterator().next())));
            } else if (materials.get(block).size() == 1) {
                String family = materials.get(block).iterator().next();
                var choices = new ArrayList<HostChoice>();
                var declared = new ArrayList<Ground>();
                for (var ground : GROUNDS) {
                    var groundTag = TagKey.create(Registries.BLOCK,
                        Identifier.fromNamespaceAndPath("c", "ores_in_ground/" + ground.oreTag()));
                    if (state.is(groundTag)) declared.add(ground);
                    String target = ground.prefix() + family + "_ore";
                    if (shared.contains(family) && ORES.get(family).contains(target) && !ORES.get(family).contains(ground.prefix() + "raw_" + family + "_ore")) {
                        choices.add(new HostChoice(ground.matches(), targetState(target)));
                    }
                }
                // A source block may be used for both hosts. Prefer the actual overwritten rock,
                // using a uniquely tagged source host only when a custom generator writes into air.
                if (declared.size() == 1) {
                    var ground = declared.getFirst();
                    var fallback = choices.stream().filter(c -> c.matches() == ground.matches()).findFirst();
                    fallback.ifPresent(c -> choices.add(new HostChoice(
                        old -> GROUNDS.stream().noneMatch(g -> g.matches().test(old)), c.target())));
                }
                if (!choices.isEmpty()) result.byHost.put(state, List.copyOf(choices));
            }
        }
        result.fixed.keySet().forEach(DeferredOreWrites::trackSource);
        result.byHost.keySet().forEach(DeferredOreWrites::trackSource);
        generic = result;
    }

    private static java.util.stream.Stream<Block> taggedBlocks(HolderLookup.Provider lookup, Identifier tag) {
        return lookup.lookupOrThrow(Registries.BLOCK).get(TagKey.create(Registries.BLOCK, tag)).stream()
            .flatMap(HolderSet::stream).map(Holder::value);
    }

    private static String naturalTarget(Identifier source, String target) {
        // The supplier uses one block ID for a deposit and compacted salt. Generation provides
        // the context needed to keep four mined salt separate from the nine-unit storage recipe.
        return source.toString().equals("mekanism:block_salt") && target.equals("salt_block") ? "salt_deposit" : target;
    }

    private static BlockState targetState(String path) {
        return BuiltInRegistries.BLOCK.get(Identifier.fromNamespaceAndPath(ReSource.ID, path)).orElseThrow().value().defaultBlockState();
    }

    public static OreOutputs genericOutputs() {
        return generic;
    }

    private static final Map<ConfiguredFeature<?, ?>, NativePlacement> NATIVE = new MapMaker().weakKeys().makeMap();
    /** One original/canonical pair per target, never a union of different host variants. */
    private record Output(Identifier source, Identifier visible) {
        Output(Identifier id) { this(id, id); }

        Set<Identifier> aliases() {
            return source.equals(visible) ? Set.of(source) : Set.of(source, visible);
        }
    }

    private static final Map<ConfiguredFeature<?, ?>, List<Output>> DECLARED_ORES = new MapMaker().weakKeys().makeMap();

    public static NativePlacement naturalPlacement(ConfiguredFeature<?, ?> feature) {
        return NATIVE.get(feature);
    }

    private static List<Output> outputsOf(ConfiguredFeature<?, ?> feature) {
        return DECLARED_ORES.computeIfAbsent(feature, key -> {
            List<OreConfiguration.TargetBlockState> targets;
            if (key.config() instanceof OreConfiguration ore) targets = ore.targetStates;
            else if (key.config() instanceof ReplaceBlockConfiguration replace) targets = replace.targetStates;
            else return List.of();
            return targets.stream().map(t -> new Output(BuiltInRegistries.BLOCK.getKey(t.state.getBlock()))).toList();
        });
    }

    public static Set<Identifier> declaredOres(ConfiguredFeature<?, ?> feature) {
        var ids = new HashSet<Identifier>();
        for (var output : outputsOf(feature)) ids.addAll(output.aliases());
        return Set.copyOf(ids);
    }

    public record PlacementPass(WorldgenConfig.EffectiveSetting setting, OreOutputs outputs) {}

    private record Plan(WorldgenConfig config, Map<Identifier, WorldgenConfig.EffectiveSetting> settings,
                        List<PlacementPass> passes) {
        WorldgenConfig.EffectiveSetting setting(Identifier id) {
            return settings.getOrDefault(id, WorldgenConfig.EffectiveSetting.UNCHANGED);
        }
    }

    private static final Map<ConfiguredFeature<?, ?>, Map<Identifier, Plan>> PLANS = new MapMaker().weakKeys().makeMap();

    private static Plan plan(ConfiguredFeature<?, ?> feature, WorldgenConfig config, Identifier dimension) {
        var byDimension = PLANS.computeIfAbsent(feature, ignored -> new java.util.concurrent.ConcurrentHashMap<>());
        var cached = byDimension.get(dimension);
        if (cached != null && cached.config() == config) return cached;
        var settings = new HashMap<Identifier, WorldgenConfig.EffectiveSetting>();
        var declared = outputsOf(feature);
        var groups = new java.util.LinkedHashMap<WorldgenConfig.EffectiveSetting, Set<Output>>();
        for (var output : declared) {
            var setting = config.resolveLive(output.aliases(), dimension);
            settings.merge(output.visible(), setting, (first, next) -> first.enabled() ? first : next);
            if (setting.enabled()) groups.computeIfAbsent(setting, ignored -> new HashSet<>()).add(output);
        }
        // Oritech combines weighted surface boulders with an independent resource node and overlay.
        // Leave those writes in the original pass, even if all boulder ores are disabled.
        boolean node = !declared.isEmpty() && RESOURCE_NODE.equals(BuiltInRegistries.FEATURE.getKey(feature.feature()));
        if (node) groups.putIfAbsent(WorldgenConfig.EffectiveSetting.UNCHANGED, Set.of());
        var passes = new ArrayList<PlacementPass>();
        var nativePlacement = naturalPlacement(feature);
        var base = nativePlacement == null ? genericOutputs() : nativePlacement.outputs();
        if (settings.isEmpty()) passes.add(new PlacementPass(WorldgenConfig.EffectiveSetting.UNCHANGED, base));
        groups.forEach((setting, selected) -> {
            boolean auxiliary = !setting.modified();
            boolean all = (!node || auxiliary) && selected.containsAll(declared);
            passes.add(new PlacementPass(setting, all ? base : new OreOutputs(base, declared, selected, auxiliary)));
        });
        // The unmodified outputs consume exactly the same random stream as in the original feature.
        passes.sort(java.util.Comparator.comparing(pass -> pass.setting().modified()));
        var plan = new Plan(config, Map.copyOf(settings), List.copyOf(passes));
        byDimension.put(dimension, plan);
        return plan;
    }

    public static List<PlacementPass> passes(ConfiguredFeature<?, ?> feature, WorldgenConfig config, Identifier dimension) {
        return plan(feature, config, dimension).passes();
    }

    private static void addNonEmptyBlockId(String raw, Set<Identifier> out) {
        if (raw == null || raw.isEmpty()) return;
        Identifier id = Identifier.tryParse(raw);
        if (id != null) out.add(id);
    }

    public static <T> Decoder<T> withNativePlacement(Decoder<T> decoder) {
        return new Decoder<>() {
            @Override
            @SuppressWarnings("unchecked") // input was verified to be a JSON object in this decoder
            public <A> DataResult<Pair<T, A>> decode(DynamicOps<A> ops, A input) {
                if (!(input instanceof JsonObject json) || !(ops instanceof ConditionalOps<?>))
                    return decoder.decode(ops, input);
                String type = idText(json, "type");
                if ("oritech:uranium_patch".equals(type) || "oritech:resource_node".equals(type)) {
                    var declared = new HashSet<Identifier>();
                    var cfg = object(json.get("config"));
                    if ("oritech:uranium_patch".equals(type) && cfg != null) {
                        addNonEmptyBlockId(text(cfg, "blockId"), declared);
                    } else if (cfg != null && cfg.get("boulderOres") instanceof JsonArray pool) {
                        for (var entry : pool) {
                            var option = object(entry);
                            if (option != null && (!option.has("weight") || (option.get("weight").isJsonPrimitive()
                                    && option.getAsJsonPrimitive("weight").isNumber()
                                    && option.get("weight").getAsInt() > 0))) {
                                String rawBlock = text(option, "block");
                                if (!rawBlock.equals("minecraft:deepslate") && !rawBlock.equals("minecraft:stone")) {
                                    addNonEmptyBlockId(rawBlock, declared);
                                }
                            }
                        }
                    }
                    return decoder.decode(ops, input).map(decoded -> {
                        if (!declared.isEmpty()) {
                            DECLARED_ORES.put((ConfiguredFeature<?, ?>) decoded.getFirst(), declared.stream().map(Output::new).toList());
                        }
                        return decoded;
                    });
                }
                if (!VEINS.contains(type) && !DISKS.contains(type)) return decoder.decode(ops, input);
                var declared = new ArrayList<Output>();
                visitOutputs(json, (state, predicate) -> {
                    var id = Identifier.tryParse(text(state, "Name"));
                    if (id != null) declared.add(new Output(id));
                });
                var canonical = json.deepCopy();
                var context = ConditionalOps.retrieveContext().codec().parse(ops, ops.emptyMap()).getOrThrow();
                var outputs = remap(canonical, context);
                if (outputs.isEmpty()) {
                    return decoder.decode(ops, input).map(decoded -> {
                        if (!declared.isEmpty()) {
                            DECLARED_ORES.put((ConfiguredFeature<?, ?>) decoded.getFirst(), List.copyOf(declared));
                        }
                        return decoded;
                    });
                }
                var paired = new ArrayList<Output>();
                visitOutputs(canonical, (state, predicate) -> {
                    var id = Identifier.tryParse(text(state, "Name"));
                    if (id != null) paired.add(new Output(declared.get(paired.size()).source(), id));
                });
                return decoder.decode(ops, input).flatMap(source ->
                    decoder.decode(ops, (A) canonical).map(target -> {
                        var targetFeature = (ConfiguredFeature<?, ?>) target.getFirst();
                        NATIVE.put(targetFeature,
                            new NativePlacement((ConfiguredFeature<?, ?>) source.getFirst(), outputs));
                        if (!paired.isEmpty()) {
                            DECLARED_ORES.put(targetFeature, List.copyOf(paired));
                        }
                        return target;
                    }));
            }
        };
    }

    // Each resource load creates its own conditional context; its pending tags may differ from
    // the previously bound registries. Weak keys release the snapshot after that load.
    private static final Map<ICondition.IContext, Set<String>> SHARED_FAMILIES =
        Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static boolean sharedTarget(String target, Set<String> families) {
        String family = MaterialFamilies.family(Identifier.fromNamespaceAndPath(ReSource.ID, target));
        return family != null && families.contains(family);
    }

    private static OreOutputs remap(JsonObject feature, ICondition.IContext context) {
        if (ReSource.packConfig().unificationMode() == PackConfig.UnificationMode.EXPLICIT_ONLY) {
            return new OreOutputs();
        }
        var choices = new IdentityHashMap<BlockState, List<Choice>>();
        visitOutputs(feature, (state, predicate) -> {
            Identifier id = Identifier.tryParse(text(state, "Name"));
            if (id == null || state.size() != 1 || id.getNamespace().equals(ReSource.ID)
                    || PackConfig.isProtectedNamespace(id.getNamespace())) return;
            var block = BuiltInRegistries.BLOCK.get(id).orElse(null);
            if (block == null || block.value() instanceof EntityBlock
                    || !block.value().getStateDefinition().getProperties().isEmpty()) return;
            var source = block.value().defaultBlockState();
            String target = replacement(context, block, hostPrefix(predicate));
            if (target != null) {
                var shared = SHARED_FAMILIES.computeIfAbsent(context, ctx -> MaterialFamilies.unifiableOreFamilies(
                    ctx.registries() instanceof HolderLookup.Provider lookups ? lookups : null, ctx));
                if (!sharedTarget(target, shared)) target = null;
            }
            var to = target == null ? source : BuiltInRegistries.BLOCK
                .get(Identifier.fromNamespaceAndPath(ReSource.ID, target)).orElseThrow().value().defaultBlockState();
            choices.computeIfAbsent(source, ignored -> new ArrayList<>()).add(new Choice(state, predicate, to));
        });
        var outputs = new OreOutputs();
        choices.forEach((source, group) -> {
            var first = group.getFirst().target();
            if (group.stream().allMatch(choice -> choice.target() == first)) {
                if (first == source) return;
                outputs.fixed.put(source, first);
            } else {
                // Some mods write one source block for multiple hosts. Remember the original host
                // of a successful write without evaluating a provider's randomized rule a second time.
                var hosts = new ArrayList<HostChoice>();
                for (var choice : group) {
                    var test = hostTest(choice.predicate());
                    if (test == null) return;
                    hosts.add(new HostChoice(test, choice.target()));
                }
                outputs.byHost.put(source, List.copyOf(hosts));
            }
            DeferredOreWrites.trackSource(source);
            for (var choice : group) {
                if (choice.target() != source) choice.json().addProperty("Name",
                    BuiltInRegistries.BLOCK.getKey(choice.target().getBlock()).toString());
            }
        });
        return outputs;
    }

    private static Predicate<BlockState> hostTest(JsonObject predicate) {
        return switch (idText(predicate, "predicate_type")) {
            case "minecraft:tag_match" -> {
                var tag = TagKey.create(Registries.BLOCK, Identifier.parse(idText(predicate, "tag")));
                yield state -> state.is(tag);
            }
            case "minecraft:block_match" -> {
                var block = BuiltInRegistries.BLOCK.get(Identifier.parse(idText(predicate, "block")));
                yield block.isEmpty() ? null : state -> state.is(block.get());
            }
            default -> null;
        };
    }

    private static boolean tagged(ICondition.IContext context, Holder<Block> block, String namespace, String path) {
        return context.getTag(TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(namespace, path))).contains(block);
    }

    private static String replacement(ICondition.IContext context, Holder<Block> source, String prefix) {
        if (tagged(context, source, ReSource.ID, "preserve_native_ores")) return null;
        String explicit = null;
        String inferred = null;
        boolean ambiguous = false;
        if (tagged(context, source, ReSource.ID, "ore_replacements/salt_block")) explicit = "salt_block";
        for (var family : ORES.entrySet()) {
            for (String target : family.getValue()) {
                if (tagged(context, source, ReSource.ID, "ore_replacements/" + target)) {
                    if (explicit != null) return null;
                    explicit = target;
                }
            }
            if (prefix == null) continue;
            String material = family.getKey();
            var common = Identifier.fromNamespaceAndPath("c", "ores/" + material);
            boolean inTag = context.getTag(TagKey.create(Registries.BLOCK, common)).contains(source)
                || context.getTag(TagKey.create(Registries.ITEM, common)).stream()
                    .anyMatch(item -> item.value() instanceof BlockItem bi && bi.getBlock() == source.value());
            if (!inTag) continue;
            String target = prefix + material + "_ore";
            if (inferred != null || !family.getValue().contains(target) || family.getValue().contains(prefix + "raw_" + material + "_ore")) {
                ambiguous = true;
            }
            inferred = target;
        }
        if (explicit != null) return naturalTarget(BuiltInRegistries.BLOCK.getKey(source.value()), explicit);
        return ambiguous ? null : inferred;
    }

    /** Possible ore blocks and mining drops in this server's active dimensions and data packs. */
    public static Set<Identifier> collectNaturalItems(MinecraftServer server) {
        var outputs = new HashSet<Identifier>();
        var features = new IdentityHashMap<ConfiguredFeature<?, ?>, Set<Identifier>>();
        var ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var wgConfig = WorldgenConfig.active();
        for (var level : server.getAllLevels()) {
            var placements = Collections.newSetFromMap(new IdentityHashMap<PlacedFeature, Boolean>());
            Identifier dimId = level.dimension().identifier();
            for (var biome : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                for (var group : biome.value().getGenerationSettings().features()) {
                    for (var placement : group) {
                        var placed = placement.value();
                        if (placements.add(placed) && enabled(level, placed)) {
                            placed.getFeatures().forEach(holder -> {
                                var feature = holder.value();
                                features.computeIfAbsent(feature, ignored -> new HashSet<>()).add(dimId);
                            });
                        }
                    }
                }
            }
        }
        for (var feature : features.keySet()) {
            Predicate<Identifier> allowed = id -> wgConfig.isEmpty() || features.get(feature).stream()
                .anyMatch(dim -> plan(feature, wgConfig, dim).setting(id).enabled());
            String type = BuiltInRegistries.FEATURE.getKey(feature.feature()).toString();
            if (!VEINS.contains(type) && !DISKS.contains(type)
                    && !type.equals("oritech:uranium_patch") && !type.equals("oritech:resource_node")) continue;
            ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, feature).result().ifPresent(json -> {
                var config = object(json.getAsJsonObject().get("config"));
                if (type.equals("oritech:uranium_patch") && config != null) {
                    addDeclaredOre(text(config, "blockId"), outputs, allowed);
                    return;
                }
                if (type.equals("oritech:resource_node") && config != null) {
                    if (oritechSurfaceBouldersEnabled() && config.get("boulderOres") instanceof JsonArray pool) {
                        for (var entry : pool) {
                            var option = object(entry);
                            if (option != null && (!option.has("weight") || (option.get("weight").isJsonPrimitive()
                                    && option.getAsJsonPrimitive("weight").isNumber() && option.get("weight").getAsInt() > 0))) {
                                addDeclaredOre(text(option, "block"), outputs, allowed);
                            }
                        }
                    }
                    return;
                }
                visitOutputs(json.getAsJsonObject(), (state, host) -> {
                    var id = Identifier.tryParse(text(state, "Name"));
                    if (id != null && id.getNamespace().equals(ReSource.ID) && allowed.test(id)) outputs.add(id);
                });
            });
        }
        Set<Identifier> withDrops = NativeMiningDrops.includeDrops(server, outputs);
        var replacements = PackGameplayHooks.clientReplacements();
        if (replacements.isEmpty()) return withDrops;
        var filtered = new HashSet<Identifier>(withDrops.size());
        for (Identifier id : withDrops) {
            Identifier mapped = replacements.get(id);
            if (mapped == null || mapped.equals(id)) {
                filtered.add(id);
            }
        }
        return Set.copyOf(filtered);
    }

    /** Compact live ore-generation summary and vertical density curve for standalone viewer pages. */
    public record OreGenEntry(
        Identifier oreBlock,
        Identifier dropItem,
        Identifier dimension,
        int minY,
        int maxY,
        String distribution,
        String summary,
        int plotMinY,
        int plotMaxY,
        int peakMinY,
        int peakMaxY,
        byte[] densityBins
    ) {
        public OreGenEntry {
            densityBins = densityBins == null ? new byte[0] : densityBins.clone();
        }

        public OreGenEntry(Identifier oreBlock, Identifier dropItem, Identifier dimension,
                           int minY, int maxY, String distribution, String summary) {
            this(oreBlock, dropItem, dimension, minY, maxY, distribution, summary,
                minY, maxY, minY, maxY, new byte[0]);
        }

        @Override
        public byte[] densityBins() {
            return densityBins.clone();
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof OreGenEntry other)) return false;
            return minY == other.minY
                && maxY == other.maxY
                && plotMinY == other.plotMinY
                && plotMaxY == other.plotMaxY
                && peakMinY == other.peakMinY
                && peakMaxY == other.peakMaxY
                && oreBlock.equals(other.oreBlock)
                && dropItem.equals(other.dropItem)
                && dimension.equals(other.dimension)
                && distribution.equals(other.distribution)
                && summary.equals(other.summary)
                && java.util.Arrays.equals(densityBins, other.densityBins);
        }

        @Override
        public int hashCode() {
            int result = java.util.Objects.hash(oreBlock, dropItem, dimension,
                minY, maxY, distribution, summary, plotMinY, plotMaxY, peakMinY, peakMaxY);
            return 31 * result + java.util.Arrays.hashCode(densityBins);
        }
    }

    private static final TagKey<net.minecraft.world.item.Item> EXTERNALLY_MANAGED = TagKey.create(
        Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, "externally_managed_materials"));

    public static List<OreGenEntry> collectWorldgenEntries(MinecraftServer server) {
        if (BuiltInRegistries.ITEM.get(EXTERNALLY_MANAGED).isPresent()) {
            return List.of();
        }
        record OreDimKey(Identifier ore, Identifier dimension) {}
        record PlacedOreTarget(WorldgenConfig.EffectiveSetting wg, double veinSize, OreDistributionGraph.HostLayer hostLayer) {}
        final class Accumulator {
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            int worldMinY = -64;
            int worldMaxY = 320;
            int veins = 0;
            double multiplier = 1.0;
            boolean multiplierModified = false;
            final Set<String> shapes = new java.util.TreeSet<>();
            final List<OreDistributionGraph.FeatureContribution> contributions = new ArrayList<>();

            int fallbackMinY = Integer.MAX_VALUE;
            int fallbackMaxY = Integer.MIN_VALUE;
            int fallbackVeins = 0;
            double fallbackMultiplier = 1.0;
            boolean fallbackMultiplierModified = false;
            boolean fallbackExplicitOverride = false;
            final Set<String> fallbackShapes = new java.util.TreeSet<>();
            final List<OreDistributionGraph.FeatureContribution> fallbackContributions = new ArrayList<>();
        }
        var byOreDim = new java.util.HashMap<OreDimKey, Accumulator>();
        var ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var wgConfig = WorldgenConfig.active();
        Identifier overworldId = Identifier.withDefaultNamespace("overworld");
        for (var level : server.getAllLevels()) {
            Identifier dimId = level.dimension().identifier();
            boolean isOverworld = overworldId.equals(dimId);
            int worldMinY = level.getMinY();
            int worldMaxY = level.getMaxY() + 1; // exclusive throughout graph building
            var seenPlacements = Collections.newSetFromMap(new IdentityHashMap<PlacedFeature, Boolean>());
            for (var biome : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                for (var group : biome.value().getGenerationSettings().features()) {
                    for (var placement : group) {
                        var placed = placement.value();
                        if (!seenPlacements.add(placed) || !enabled(level, placed)) continue;
                        var placedOres = new java.util.HashMap<Identifier, List<PlacedOreTarget>>();
                        placed.getFeatures().forEach(holder -> {
                            var feature = holder.value();
                            String type = BuiltInRegistries.FEATURE.getKey(feature.feature()).toString();
                            if (!VEINS.contains(type) && !DISKS.contains(type)) return;
                            ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, feature).result().ifPresent(json -> {
                                JsonObject root = json.getAsJsonObject();
                                double veinSize = parseFeatureVeinSize(root, DISKS.contains(type));
                                visitOutputs(root, (state, predicate) -> {
                                    var id = Identifier.tryParse(text(state, "Name"));
                                    if (id != null && id.getNamespace().equals(ReSource.ID)) {
                                        var wg = wgConfig.isEmpty() ? WorldgenConfig.EffectiveSetting.UNCHANGED
                                            : plan(feature, wgConfig, dimId).setting(id);
                                        if (!wg.enabled()) return;
                                        var hostLayer = resolveHostLayer(isOverworld, id, predicate);
                                        placedOres.computeIfAbsent(id, ignored -> new ArrayList<>())
                                            .add(new PlacedOreTarget(wg, veinSize, hostLayer));
                                    }
                                });
                            });
                        });
                        if (placedOres.isEmpty()) continue;

                        int baseMinY = worldMinY;
                        int baseMaxY = worldMaxY - 1;
                        int basePlateau = 0;
                        int baseInner = 1;
                        String baseShapeLabel = "uniform";
                        OreDistributionGraph.Shape baseShape = OreDistributionGraph.Shape.UNIFORM;
                        double[] baseSampledPmf = null;
                        double triesPerChunk = 1.0;
                        var placementJson = PlacedFeature.DIRECT_CODEC.encodeStart(ops, placed).result();
                        if (placementJson.isPresent() && placementJson.get().isJsonObject()
                                && placementJson.get().getAsJsonObject().get("placement") instanceof JsonArray mods) {
                            for (int modIdx = 0; modIdx < mods.size(); modIdx++) {
                                var mod = object(mods.get(modIdx));
                                if (mod == null) continue;
                                String modType = idText(mod, "type");
                                if (modType.equals("minecraft:height_range")) {
                                    var height = object(mod.get("height"));
                                    if (height != null) {
                                        String hType = idText(height, "type");
                                        boolean standardHeight = switch (hType) {
                                            case "minecraft:trapezoid" -> {
                                                baseShape = OreDistributionGraph.Shape.TRAPEZOID;
                                                baseShapeLabel = "trapezoid";
                                                baseSampledPmf = null;
                                                if (height.has("plateau") && height.get("plateau").isJsonPrimitive()) {
                                                    basePlateau = Math.max(0, height.get("plateau").getAsInt());
                                                }
                                                yield true;
                                            }
                                            case "minecraft:biased_to_bottom" -> {
                                                baseShape = OreDistributionGraph.Shape.BIASED_TO_BOTTOM;
                                                baseShapeLabel = "biased";
                                                baseSampledPmf = null;
                                                if (height.has("inner") && height.get("inner").isJsonPrimitive()) {
                                                    baseInner = Math.max(1, height.get("inner").getAsInt());
                                                }
                                                yield true;
                                            }
                                            case "minecraft:very_biased_to_bottom" -> {
                                                baseShape = OreDistributionGraph.Shape.VERY_BIASED_TO_BOTTOM;
                                                baseShapeLabel = "biased";
                                                baseSampledPmf = null;
                                                if (height.has("inner") && height.get("inner").isJsonPrimitive()) {
                                                    baseInner = Math.max(1, height.get("inner").getAsInt());
                                                }
                                                yield true;
                                            }
                                            case "", "minecraft:constant" -> {
                                                baseShape = OreDistributionGraph.Shape.CONSTANT;
                                                baseShapeLabel = "constant";
                                                baseSampledPmf = null;
                                                Integer val = parseVerticalAnchor(hType.isEmpty() ? height : height.get("value"), worldMinY, worldMaxY);
                                                if (val != null) {
                                                    baseMinY = val;
                                                    baseMaxY = val;
                                                }
                                                yield true;
                                            }
                                            case "minecraft:uniform" -> {
                                                baseShape = OreDistributionGraph.Shape.UNIFORM;
                                                baseShapeLabel = "uniform";
                                                baseSampledPmf = null;
                                                yield true;
                                            }
                                            default -> false;
                                        };
                                        if (standardHeight) {
                                            Integer lo = parseVerticalAnchor(height.get("min_inclusive"), worldMinY, worldMaxY);
                                            Integer hi = parseVerticalAnchor(height.get("max_inclusive"), worldMinY, worldMaxY);
                                            if (lo != null) baseMinY = lo;
                                            if (hi != null) baseMaxY = hi;
                                        } else {
                                            SampledHeight sampled = sampleCustomHeightRange(level, placed, modIdx, worldMinY, worldMaxY);
                                            if (sampled != null) {
                                                baseMinY = sampled.minY();
                                                baseMaxY = sampled.maxY();
                                                baseShape = OreDistributionGraph.Shape.SAMPLED;
                                                baseShapeLabel = sampled.shapeLabel();
                                                baseSampledPmf = sampled.pmf();
                                            } else {
                                                baseShape = OreDistributionGraph.Shape.UNIFORM;
                                                baseShapeLabel = "uniform";
                                                baseSampledPmf = null;
                                            }
                                        }
                                    }
                                } else if (modType.equals("minecraft:heightmap")) {
                                    baseShape = OreDistributionGraph.Shape.SURFACE;
                                    baseShapeLabel = "surface";
                                    baseSampledPmf = null;
                                } else if (modType.equals("minecraft:count")) {
                                    double expected = parseExpectedInt(mod.get("count"), Double.NaN);
                                    if (Double.isNaN(expected)) {
                                        expected = sampleCustomCount(level, placed, modIdx);
                                    }
                                    triesPerChunk *= Math.max(0.0, expected);
                                } else if (modType.equals("minecraft:rarity_filter")) {
                                    if (mod.has("chance") && mod.get("chance").isJsonPrimitive()) {
                                        int chance = mod.get("chance").getAsInt();
                                        if (chance > 0) triesPerChunk /= chance;
                                    }
                                } else if (modType.equals("minecraft:count_on_every_layer")) {
                                    double expected = parseExpectedInt(mod.get("count"), Double.NaN);
                                    if (Double.isNaN(expected)) {
                                        expected = sampleCustomCount(level, placed, modIdx);
                                    }
                                    triesPerChunk *= Math.max(0.0, expected) * 4.0;
                                }
                            }
                        }
                        if (triesPerChunk <= 0.0) continue;
                        if (baseMinY > baseMaxY) { int t = baseMinY; baseMinY = baseMaxY; baseMaxY = t; }
                        for (var oreEntry : placedOres.entrySet()) {
                            Identifier ore = oreEntry.getKey();
                            List<PlacedOreTarget> targets = oreEntry.getValue();
                            boolean countedVein = false;
                            boolean countedFallbackVein = false;
                            double targetShare = 1.0 / Math.max(1, targets.size());
                            for (PlacedOreTarget target : targets) {
                                WorldgenConfig.EffectiveSetting wg = target.wg();
                                boolean resample = wg.minY() != null && wg.maxY() != null;
                                int minY = resample ? worldMinY : baseMinY;
                                int maxY = resample ? worldMaxY - 1 : baseMaxY;
                                if (wg.minY() != null) minY = Math.max(minY, wg.minY());
                                if (wg.maxY() != null) maxY = Math.min(maxY, wg.maxY());
                                if (minY > maxY) continue;
                                String shapeLabel = resample ? "uniform" : baseShapeLabel;
                                double weight = triesPerChunk * target.veinSize() * wg.countMultiplier() * targetShare;
                                var contribution = resample
                                    ? new OreDistributionGraph.FeatureContribution(
                                        OreDistributionGraph.Shape.UNIFORM, minY, maxY, 0, 1, weight, target.hostLayer())
                                    : new OreDistributionGraph.FeatureContribution(baseShape, baseMinY, baseMaxY,
                                        basePlateau, baseInner, weight, target.hostLayer(), baseSampledPmf).clipped(minY, maxY);
                                if (contribution.weight() <= 0.0) continue;
                                boolean hostCompatible = switch (target.hostLayer()) {
                                    case ANY -> true;
                                    case OVERWORLD_STONE -> maxY >= 0;
                                    case OVERWORLD_DEEPSLATE -> minY <= 7;
                                };
                                boolean explicitYOverride = wg.minY() != null || wg.maxY() != null;
                                var acc = byOreDim.computeIfAbsent(new OreDimKey(ore, dimId), k -> new Accumulator());
                                acc.worldMinY = worldMinY;
                                acc.worldMaxY = worldMaxY;
                                if (hostCompatible) {
                                    acc.minY = Math.min(acc.minY, minY);
                                    acc.maxY = Math.max(acc.maxY, maxY);
                                    if (!countedVein) {
                                        acc.veins++;
                                        countedVein = true;
                                    }
                                    acc.shapes.add(shapeLabel);
                                    if (Math.abs(wg.countMultiplier() - 1.0) > 1e-9) {
                                        acc.multiplier = wg.countMultiplier();
                                        acc.multiplierModified = true;
                                    }
                                    acc.contributions.add(contribution);
                                } else {
                                    acc.fallbackMinY = Math.min(acc.fallbackMinY, minY);
                                    acc.fallbackMaxY = Math.max(acc.fallbackMaxY, maxY);
                                    if (!countedFallbackVein) {
                                        acc.fallbackVeins++;
                                        countedFallbackVein = true;
                                    }
                                    acc.fallbackShapes.add(shapeLabel);
                                    if (Math.abs(wg.countMultiplier() - 1.0) > 1e-9) {
                                        acc.fallbackMultiplier = wg.countMultiplier();
                                        acc.fallbackMultiplierModified = true;
                                    }
                                    if (explicitYOverride) {
                                        acc.fallbackExplicitOverride = true;
                                    }
                                    acc.fallbackContributions.add(contribution);
                                }
                            }
                        }
                    }
                }
            }
        }
        if (byOreDim.isEmpty()) return List.of();
        var replacements = PackGameplayHooks.clientReplacements();
        var dropCache = new HashMap<Identifier, Identifier>();
        var entries = new ArrayList<OreGenEntry>(byOreDim.size());
        for (var e : byOreDim.entrySet()) {
            Accumulator acc = e.getValue();
            boolean usePrimary = !acc.contributions.isEmpty();
            if (!usePrimary && (!acc.fallbackExplicitOverride || acc.fallbackContributions.isEmpty())) {
                // Skip Overworld ore entries whose every feature lies completely outside their host rock
                // (e.g. a mountain-only feature that also listed deepslate_ore_replaceables).
                continue;
            }
            List<OreDistributionGraph.FeatureContribution> activeContributions = usePrimary
                ? acc.contributions : acc.fallbackContributions;
            int activeVeins = usePrimary ? acc.veins : acc.fallbackVeins;
            Set<String> activeShapes = usePrimary ? acc.shapes : acc.fallbackShapes;
            int activeMinY = usePrimary ? acc.minY : acc.fallbackMinY;
            int activeMaxY = usePrimary ? acc.maxY : acc.fallbackMaxY;
            boolean activeMultMod = usePrimary ? acc.multiplierModified : acc.fallbackMultiplierModified;
            double activeMult = usePrimary ? acc.multiplier : acc.fallbackMultiplier;

            Identifier ore = e.getKey().ore();
            Identifier drop = dropCache.computeIfAbsent(ore, id -> {
                var drops = NativeMiningDrops.includeDrops(server, Set.of(id));
                Identifier raw = drops.stream().filter(d -> !d.equals(id)).sorted().findFirst().orElse(id);
                return replacements.getOrDefault(raw, raw);
            });
            OreDistributionGraph.ComputedCurve curve = OreDistributionGraph.compute(
                activeContributions, acc.worldMinY, acc.worldMaxY);
            int displayMinY = curve.densityBins().length > 0 ? curve.effectiveMinY() : activeMinY;
            int displayMaxY = curve.densityBins().length > 0 ? curve.effectiveMaxY() : activeMaxY;
            String dist = String.join("/", activeShapes);
            String multSuffix = activeMultMod
                ? String.format(java.util.Locale.ROOT, " · x%.2f", activeMult).replaceAll("\\.?0+$", "")
                : "";
            String summary = activeVeins + (activeVeins == 1 ? " feature" : " features")
                + " · Y " + displayMinY + ".." + displayMaxY + multSuffix;
            entries.add(new OreGenEntry(
                ore, drop, e.getKey().dimension(),
                displayMinY, displayMaxY, dist, summary,
                curve.plotMinY(), curve.plotMaxY(), curve.peakMinY(), curve.peakMaxY(), curve.densityBins()));
        }
        entries.sort(java.util.Comparator.comparing((OreGenEntry o) -> o.oreBlock().toString())
            .thenComparing(o -> o.dimension().toString()));
        return List.copyOf(entries);
    }

    private record SampledHeight(int minY, int maxY, double[] pmf, String shapeLabel) {}

    private static final int CUSTOM_HEIGHT_SAMPLES = 16384;
    private static final int CUSTOM_COUNT_SAMPLES = 32;

    /** Deterministically samples any mod's custom HeightProvider via vanilla PlacementModifier API. */
    private static SampledHeight sampleCustomHeightRange(ServerLevel level, PlacedFeature placed,
                                                         int modIdx, int worldMinY, int worldMaxY) {
        HeightRangePlacement hrp = findModifier(placed.placement(), modIdx, HeightRangePlacement.class);
        if (hrp == null) return null;
        int height = worldMaxY - worldMinY;
        if (height <= 0) return null;
        try {
            var ctx = new PlacementContext(level, level.getChunkSource().getGenerator(), Optional.of(placed));
            var rng = RandomSource.create(0x5253_4F52_45L);
            int[] counts = new int[height];
            int total = 0;
            int lo = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            for (int i = 0; i < CUSTOM_HEIGHT_SAMPLES; i++) {
                var posOpt = hrp.getPositions(ctx, rng, BlockPos.ZERO).findFirst();
                if (posOpt.isEmpty()) continue;
                int y = posOpt.get().getY();
                // Discard out-of-bounds samples (just like chunk generation does) instead of clamping
                // them onto worldMinY / worldMaxY - 1, which would create artificial edge spikes.
                if (y < worldMinY || y >= worldMaxY) continue;
                counts[y - worldMinY]++;
                total++;
                if (y < lo) lo = y;
                if (y > hi) hi = y;
            }
            if (total == 0 || lo > hi) return null;
            double[] rawPmf = new double[hi - lo + 1];
            for (int y = lo; y <= hi; y++) {
                rawPmf[y - lo] = counts[y - worldMinY] / (double) total;
            }
            double[] pmf = OreDistributionGraph.smoothSampledPmf(rawPmf);
            String label = OreDistributionGraph.classifySampledShape(lo, pmf);
            return new SampledHeight(lo, hi, pmf, label);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Deterministically samples any mod's custom CountPlacement IntProvider via vanilla PlacementModifier API. */
    private static double sampleCustomCount(ServerLevel level, PlacedFeature placed, int modIdx) {
        CountPlacement cp = findModifier(placed.placement(), modIdx, CountPlacement.class);
        if (cp == null) return 1.0;
        try {
            var ctx = new PlacementContext(level, level.getChunkSource().getGenerator(), Optional.of(placed));
            var rng = RandomSource.create(0x5253_434E_54L);
            long total = 0;
            for (int i = 0; i < CUSTOM_COUNT_SAMPLES; i++) {
                total += cp.getPositions(ctx, rng, BlockPos.ZERO).count();
            }
            return total / (double) CUSTOM_COUNT_SAMPLES;
        } catch (RuntimeException ignored) {
            return 1.0;
        }
    }

    private static <T extends PlacementModifier> T findModifier(List<PlacementModifier> modifiers, int preferredIdx, Class<T> type) {
        if (preferredIdx >= 0 && preferredIdx < modifiers.size() && type.isInstance(modifiers.get(preferredIdx))) {
            return type.cast(modifiers.get(preferredIdx));
        }
        for (PlacementModifier modifier : modifiers) {
            if (type.isInstance(modifier)) {
                return type.cast(modifier);
            }
        }
        return null;
    }

    private static OreDistributionGraph.HostLayer resolveHostLayer(boolean isOverworld, Identifier oreId, JsonObject predicate) {
        if (!isOverworld) return OreDistributionGraph.HostLayer.ANY;
        String prefix = hostPrefix(predicate);
        if ("deepslate_".equals(prefix) || oreId.getPath().startsWith("deepslate_")) {
            return OreDistributionGraph.HostLayer.OVERWORLD_DEEPSLATE;
        }
        if ("".equals(prefix)) {
            return OreDistributionGraph.HostLayer.OVERWORLD_STONE;
        }
        return OreDistributionGraph.HostLayer.ANY;
    }

    private static double parseFeatureVeinSize(JsonObject featureRoot, boolean isDisk) {
        var config = object(featureRoot.get("config"));
        if (config == null) return 4.0;
        if (isDisk) {
            double r = parseExpectedInt(config.get("radius"), 3.0);
            return Math.max(1.0, r * r);
        }
        if (config.has("size") && config.get("size").isJsonPrimitive() && config.get("size").getAsJsonPrimitive().isNumber()) {
            return Math.max(1.0, config.get("size").getAsDouble());
        }
        return 4.0;
    }

    private static double parseExpectedInt(JsonElement el, double fallback) {
        if (el == null || el.isJsonNull()) return fallback;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return el.getAsDouble();
        }
        var obj = object(el);
        if (obj == null) return fallback;
        String type = idText(obj, "type");
        return switch (type) {
            case "minecraft:constant" -> obj.has("value") && obj.get("value").isJsonPrimitive()
                ? obj.get("value").getAsDouble() : fallback;
            case "minecraft:uniform", "minecraft:biased_to_bottom" -> {
                double lo = obj.has("min_inclusive") && obj.get("min_inclusive").isJsonPrimitive()
                    ? obj.get("min_inclusive").getAsDouble() : fallback;
                double hi = obj.has("max_inclusive") && obj.get("max_inclusive").isJsonPrimitive()
                    ? obj.get("max_inclusive").getAsDouble() : lo;
                yield "minecraft:biased_to_bottom".equals(type) ? lo + (hi - lo) * 0.35 : 0.5 * (lo + hi);
            }
            case "minecraft:clamped" -> {
                double inner = parseExpectedInt(obj.get("source"), fallback);
                double lo = obj.has("min_inclusive") && obj.get("min_inclusive").isJsonPrimitive()
                    ? obj.get("min_inclusive").getAsDouble() : inner;
                double hi = obj.has("max_inclusive") && obj.get("max_inclusive").isJsonPrimitive()
                    ? obj.get("max_inclusive").getAsDouble() : inner;
                yield Math.max(lo, Math.min(hi, inner));
            }
            case "minecraft:clamped_normal" -> {
                double mean = obj.has("mean") && obj.get("mean").isJsonPrimitive()
                    ? obj.get("mean").getAsDouble() : fallback;
                double lo = obj.has("min_inclusive") && obj.get("min_inclusive").isJsonPrimitive()
                    ? obj.get("min_inclusive").getAsDouble() : mean;
                double hi = obj.has("max_inclusive") && obj.get("max_inclusive").isJsonPrimitive()
                    ? obj.get("max_inclusive").getAsDouble() : mean;
                yield Math.max(lo, Math.min(hi, mean));
            }
            case "minecraft:weighted_list" -> {
                if (!(obj.get("distribution") instanceof JsonArray dist) || dist.isEmpty()) yield fallback;
                double weightedSum = 0.0;
                double totalWeight = 0.0;
                for (var entryEl : dist) {
                    var entry = object(entryEl);
                    if (entry == null) continue;
                    double w = entry.has("weight") && entry.get("weight").isJsonPrimitive()
                        ? entry.get("weight").getAsDouble() : 1.0;
                    if (w <= 0.0) continue;
                    weightedSum += w * parseExpectedInt(entry.get("data"), fallback);
                    totalWeight += w;
                }
                yield totalWeight > 0.0 ? weightedSum / totalWeight : fallback;
            }
            default -> fallback;
        };
    }

    private static Integer parseVerticalAnchor(JsonElement el, int worldMinY, int worldMaxY) {
        var obj = object(el);
        if (obj == null) return null;
        if (obj.has("absolute") && obj.get("absolute").isJsonPrimitive()) return obj.get("absolute").getAsInt();
        if (obj.has("above_bottom") && obj.get("above_bottom").isJsonPrimitive()) return worldMinY + obj.get("above_bottom").getAsInt();
        if (obj.has("below_top") && obj.get("below_top").isJsonPrimitive()) return worldMaxY - 1 - obj.get("below_top").getAsInt();
        return null;
    }

    private static boolean oritechSurfaceBouldersEnabled() {
        for (var config : ModConfigs.getModConfigs("oritech")) {
            if (config.getSpec() instanceof ModConfigSpec spec && spec.isLoaded()
                    && spec.getValues().get("worldGeneration.easyFindFeatures") instanceof ModConfigSpec.BooleanValue flag) {
                return flag.get();
            }
        }
        return false;
    }

    private static void addDeclaredOre(String name, Set<Identifier> outputs, Predicate<Identifier> allowed) {
        var id = Identifier.tryParse(name);
        if (id == null || !allowed.test(id)) return;
        if (id.getNamespace().equals(ReSource.ID)) {
            if (ORES.values().stream().anyMatch(variants -> variants.contains(id.getPath()))) outputs.add(id);
        } else {
            BuiltInRegistries.BLOCK.get(id).ifPresent(block -> {
                var target = generic.target(block.value().defaultBlockState(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                if (target != null) outputs.add(BuiltInRegistries.BLOCK.getKey(target.getBlock()));
            });
        }
    }

    private static boolean enabled(ServerLevel level, PlacedFeature placement) {
        for (var modifier : placement.placement()) {
            // These filters only read config switches. Sampling rarity or location filters would hide real deposits.
            if (CONFIG_SWITCHES.contains(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.getKey(modifier.type()))) {
                var context = new PlacementContext(level, level.getChunkSource().getGenerator(), Optional.of(placement));
                if (modifier.getPositions(context, RandomSource.create(0), BlockPos.ZERO).findAny().isEmpty()) return false;
            }
        }
        return true;
    }
}
