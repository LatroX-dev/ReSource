package dev.latrox.resourceunified.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.migration.MaterialCandidates;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Optional centralized ore and worldgen management loaded from {@code config/resourceunified/worldgen.json}.
 *
 * <p>When absent, {@link #EMPTY} is active with zero runtime overhead and zero changes to chunk
 * generation. When present, rules can enable/disable ores, scale vein frequency ({@code count_multiplier}),
 * adjust vertical bounds ({@code min_y} / {@code max_y}), and restrict dimensions across all mods in one file.
 */
public final class WorldgenConfig {
    public static final int SCHEMA_VERSION = 1;
    public static final String CONFIG_RELATIVE_PATH = "resourceunified/worldgen.json";
    public static final String CONFIG_PROPERTY = "resourceunified.worldgenConfig";
    public static final String DIAGNOSTICS_FILENAME = "resourceunified-worldgen-diagnostics.json";
    public static final double MAX_COUNT_MULTIPLIER = 16.0;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final Set<String> ROOT_KEYS = Set.of("schema_version", "rules");
    private static final Set<String> RULE_KEYS = Set.of(
        "target", "enabled", "count_multiplier", "min_y", "max_y", "dimensions", "exclude_dimensions");
    private static final Pattern MATERIAL_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,47}");
    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");

    public static final WorldgenConfig EMPTY = new WorldgenConfig(SCHEMA_VERSION, List.of(), null);

    private static volatile WorldgenConfig active = EMPTY;

    private static final TagKey<Block> ORES = TagKey.create(Registries.BLOCK, Identifier.parse("c:ores"));

    // Vanilla also uses OreConfiguration for dirt, granite, gravel, tuff and other terrain.
    // Broad selectors must match the product, not the implementation of the feature.
    static boolean oreOutput(Identifier id, BiPredicate<Identifier, TagKey<Block>> blockInTag) {
        String path = id.getPath();
        return path.endsWith("_ore") || path.startsWith("ore_")
            || (path.equals("ancient_debris") && id.getNamespace().equals("minecraft"))
            || (path.equals("block_salt") && id.getNamespace().equals("mekanism"))
            || (path.equals("salt_deposit") && id.getNamespace().equals("resourceunified"))
            || blockInTag.test(id, ORES);
    }

    public enum TargetKind {
        ALL,
        MOD,
        TAG,
        BLOCK,
        MATERIAL
    }

    public record Rule(
        String rawTarget,
        TargetKind kind,
        @Nullable String value,
        @Nullable Identifier identifier,
        @Nullable TagKey<Block> tagKey,
        @Nullable Boolean enabled,
        @Nullable Double countMultiplier,
        @Nullable Integer minY,
        @Nullable Integer maxY,
        Set<Identifier> dimensions,
        Set<Identifier> excludeDimensions
    ) {
        public boolean matchesAnyBlock(Set<Identifier> blockIds, BiPredicate<Identifier, TagKey<Block>> blockInTag) {
            if (blockIds.isEmpty()) {
                return false;
            }
            return switch (kind) {
                case ALL -> blockIds.stream().anyMatch(id -> oreOutput(id, blockInTag));
                case MOD -> {
                    for (Identifier id : blockIds) {
                        if (value != null && value.equals(id.getNamespace()) && oreOutput(id, blockInTag)) {
                            yield true;
                        }
                    }
                    yield false;
                }
                case BLOCK -> identifier != null && blockIds.contains(identifier);
                case TAG -> {
                    if (tagKey == null) yield false;
                    for (Identifier id : blockIds) {
                        if (blockInTag.test(id, tagKey)) {
                            yield true;
                        }
                    }
                    yield false;
                }
                case MATERIAL -> {
                    if (value == null) yield false;
                    for (Identifier id : blockIds) {
                        if (MaterialCandidates.oreHost(id.getPath(), value) != null) {
                            yield true;
                        }
                        if (tagKey != null && blockInTag.test(id, tagKey)) {
                            yield true;
                        }
                        if (dev.latrox.resourceunified.ReSource.ID.equals(id.getNamespace())) {
                            // Avoid prefix-fallback misclassification for custom materials sharing a built-in prefix
                            // (e.g. resourceunified:tin_alloy_ore must not match target "tin").
                            String knownFamily = MaterialFamilies.family(id);
                            if (value.equals(knownFamily) && (id.getPath().endsWith("_" + value + "_ore")
                                    || id.getPath().equals(value + "_ore")
                                    || MaterialCandidates.oreHost(id.getPath(), value) != null)) {
                                yield true;
                            }
                        }
                    }
                    yield false;
                }
            };
        }
    }

    public record EffectiveSetting(
        boolean enabled,
        double countMultiplier,
        @Nullable Integer minY,
        @Nullable Integer maxY,
        boolean modified
    ) {
        public static final EffectiveSetting UNCHANGED = new EffectiveSetting(true, 1.0, null, null, false);
    }

    private record NoiseSettings(EffectiveSetting copper, EffectiveSetting iron) {}

    private final Map<Identifier, NoiseSettings> noiseSettings = new java.util.concurrent.ConcurrentHashMap<>();

    /** Cache by dimension on this immutable config instance, discarded automatically on reload. */
    public EffectiveSetting noiseSetting(Identifier dimension, boolean copper) {
        var settings = noiseSettings.get(dimension);
        if (settings == null) {
            settings = noiseSettings.computeIfAbsent(dimension, id -> new NoiseSettings(
                resolveLive(Set.of(Identifier.withDefaultNamespace("copper_ore")), id),
                resolveLive(Set.of(Identifier.withDefaultNamespace("deepslate_iron_ore")), id)));
        }
        return copper ? settings.copper() : settings.iron();
    }

    private final int schemaVersion;
    private final List<Rule> rules;
    private final List<Rule> orderedRules;
    private final @Nullable String sourceLabel;

    private WorldgenConfig(int schemaVersion, List<Rule> rules, @Nullable String sourceLabel) {
        this.schemaVersion = schemaVersion;
        this.rules = List.copyOf(rules);
        // Stably sort ascending by target specificity (ALL < MOD < MATERIAL/TAG < BLOCK) so narrower
        // rules always evaluate after broader ones while preserving declaration order within each tier.
        this.orderedRules = this.rules.stream()
            .sorted(Comparator.comparingInt(r -> targetSpecificity(r.kind())))
            .toList();
        this.sourceLabel = sourceLabel;
    }

    public static WorldgenConfig active() {
        return active;
    }

    public static void setActive(WorldgenConfig config) {
        active = config == null ? EMPTY : config;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public List<Rule> rules() {
        return rules;
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    public @Nullable String sourceLabel() {
        return sourceLabel;
    }

    public static Path resolveConfigPath(Path configDir) {
        String override = System.getProperty(CONFIG_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return configDir.resolve(CONFIG_RELATIVE_PATH);
    }

    public static WorldgenConfig loadFromConfigDir(Path configDir, Path logsDir) {
        String override = System.getProperty(CONFIG_PROPERTY);
        boolean explicitOverride = override != null && !override.isBlank();
        Path configPath = explicitOverride ? Path.of(override) : configDir.resolve(CONFIG_RELATIVE_PATH);
        Path diagnosticsPath = logsDir.resolve(DIAGNOSTICS_FILENAME);
        WorldgenConfig loaded = load(configPath, explicitOverride, diagnosticsPath);
        active = loaded;
        return loaded;
    }

    /** Soft reload used on datapack reload; keeps previous valid config if the edited file is invalid. */
    public static void reloadFromConfigDir(Path configDir, Path logsDir) {
        String override = System.getProperty(CONFIG_PROPERTY);
        boolean explicitOverride = override != null && !override.isBlank();
        Path configPath = explicitOverride ? Path.of(override) : configDir.resolve(CONFIG_RELATIVE_PATH);
        Path diagnosticsPath = logsDir.resolve(DIAGNOSTICS_FILENAME);
        try {
            active = load(configPath, explicitOverride, diagnosticsPath);
        } catch (PackValidationException ex) {
            LOGGER.error("ReSource failed to reload worldgen config; keeping previous active rules: {}", ex.getMessage());
        }
    }

    public static WorldgenConfig load(Path configPath, boolean mustExist, @Nullable Path diagnosticsPath) {
        if (!Files.exists(configPath)) {
            if (mustExist) {
                var errors = List.of("Configured ReSource worldgen file does not exist: " + configPath.toAbsolutePath());
                writeDiagnostics(diagnosticsPath, configPath.toString(), errors);
                throw new PackValidationException("ReSource worldgen configuration missing (" + configPath + ")", errors);
            }
            return EMPTY;
        }
        String raw;
        try {
            raw = Files.readString(configPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            var errors = List.of("Unable to read " + configPath + ": " + ex.getMessage());
            writeDiagnostics(diagnosticsPath, configPath.toString(), errors);
            throw new PackValidationException("Failed to read ReSource worldgen configuration", errors);
        }
        try {
            WorldgenConfig config = parse(raw, configPath.toString());
            if (diagnosticsPath != null) {
                Files.deleteIfExists(diagnosticsPath);
            }
            LOGGER.info("ReSource loaded worldgen configuration ({} rule(s)) from {}", config.rules().size(), configPath);
            return config;
        } catch (PackValidationException ex) {
            writeDiagnostics(diagnosticsPath, configPath.toString(), ex.diagnostics());
            throw ex;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to manage worldgen diagnostics file " + diagnosticsPath, ex);
        }
    }

    public static WorldgenConfig parse(String jsonText, String sourceLabel) {
        List<String> errors = new ArrayList<>();
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(jsonText);
        } catch (JsonParseException ex) {
            throw new PackValidationException("Malformed JSON in ReSource worldgen configuration (" + sourceLabel + ")",
                List.of("JSON syntax error: " + ex.getMessage()));
        }
        if (!parsed.isJsonObject()) {
            throw new PackValidationException("Invalid ReSource worldgen configuration (" + sourceLabel + ")",
                List.of("Root value must be a JSON object"));
        }
        JsonObject root = parsed.getAsJsonObject();
        checkUnknownKeys(root, "$", ROOT_KEYS, errors);

        int version = parseSchemaVersion(root, errors);
        List<Rule> rules = parseRules(root, errors);
        if (!errors.isEmpty()) {
            throw new PackValidationException(
                "Invalid ReSource worldgen configuration (" + sourceLabel + ") — " + errors.size() + " validation error(s):",
                errors);
        }
        return new WorldgenConfig(version, rules, sourceLabel);
    }

    /** Resolves effective worldgen rules for a feature's ore blocks in the given dimension using live block tags. */
    public EffectiveSetting resolveLive(Set<Identifier> blockIds, Identifier dimensionId) {
        if (rules.isEmpty() || blockIds.isEmpty()) {
            return EffectiveSetting.UNCHANGED;
        }
        return resolve(blockIds, dimensionId, (id, tag) ->
            BuiltInRegistries.BLOCK.get(id).map(holder -> holder.is(tag)
                || (tag.equals(ORES) && holder.tags().anyMatch(t -> t.location().getNamespace().equals("c")
                    && t.location().getPath().startsWith("ores/")))).orElse(false));
    }

    /** Pure deterministic resolution usable from both live chunk generation and unit tests. */
    public EffectiveSetting resolve(Set<Identifier> blockIds, Identifier dimensionId,
                                    BiPredicate<Identifier, TagKey<Block>> blockInTag) {
        if (rules.isEmpty() || blockIds.isEmpty()) {
            return EffectiveSetting.UNCHANGED;
        }
        boolean matched = false;
        boolean enabled = true;
        // Track active dimension whitelists per rawTarget (with specificity) so same-tier rules
        // union cleanly while higher-specificity rules override lower-specificity ones.
        Map<String, WhitelistEntry> whitelists = new LinkedHashMap<>();
        double countMultiplier = 1.0;
        Integer minY = null;
        Integer maxY = null;

        for (Rule rule : orderedRules) {
            if (!rule.matchesAnyBlock(blockIds, blockInTag)) {
                continue;
            }
            matched = true;
            int spec = targetSpecificity(rule.kind());
            boolean ruleDisables = Boolean.FALSE.equals(rule.enabled())
                || (rule.countMultiplier() != null && rule.countMultiplier() <= 0.0);
            if (rule.excludeDimensions().contains(dimensionId)) {
                if (!ruleDisables) {
                    enabled = false;
                }
                continue;
            }
            if (!rule.dimensions().isEmpty()) {
                boolean positiveWhitelist = !ruleDisables;
                if (positiveWhitelist) {
                    whitelists.computeIfAbsent(rule.rawTarget(), k -> new WhitelistEntry(spec, new HashSet<>()))
                        .dimensions().addAll(rule.dimensions());
                }
                if (!rule.dimensions().contains(dimensionId)) {
                    continue;
                }
                if (positiveWhitelist) {
                    enabled = true;
                    if (countMultiplier <= 0.0 && rule.countMultiplier() == null) {
                        countMultiplier = 1.0;
                    }
                } else if (Boolean.FALSE.equals(rule.enabled())) {
                    enabled = false;
                }
            } else if (rule.enabled() != null) {
                whitelists.entrySet().removeIf(e -> e.getValue().specificity() <= spec);
                enabled = rule.enabled();
                if (enabled && countMultiplier <= 0.0 && rule.countMultiplier() == null) {
                    countMultiplier = 1.0;
                }
            }
            if (rule.countMultiplier() != null) {
                countMultiplier = rule.countMultiplier();
            }
            if (rule.minY() != null && rule.maxY() != null) {
                minY = rule.minY();
                maxY = rule.maxY();
            } else if (rule.minY() != null) {
                minY = rule.minY();
                if (maxY != null && minY > maxY) {
                    maxY = null;
                }
            } else if (rule.maxY() != null) {
                maxY = rule.maxY();
                if (minY != null && maxY < minY) {
                    minY = null;
                }
            }
        }
        if (!matched) {
            return EffectiveSetting.UNCHANGED;
        }
        if (!whitelists.isEmpty()) {
            int maxSpec = -1;
            for (WhitelistEntry entry : whitelists.values()) {
                if (entry.specificity() > maxSpec) maxSpec = entry.specificity();
            }
            boolean allowedByMaxSpec = false;
            for (WhitelistEntry entry : whitelists.values()) {
                if (entry.specificity() == maxSpec && entry.dimensions().contains(dimensionId)) {
                    allowedByMaxSpec = true;
                    break;
                }
            }
            if (!allowedByMaxSpec) {
                enabled = false;
            }
        }
        if (countMultiplier <= 0.0) {
            enabled = false;
        }
        boolean modified = !enabled || Math.abs(countMultiplier - 1.0) > 1e-9 || minY != null || maxY != null;
        return new EffectiveSetting(enabled, countMultiplier, minY, maxY, modified);
    }

    private record WhitelistEntry(int specificity, Set<Identifier> dimensions) {}

    private static int targetSpecificity(TargetKind kind) {
        return switch (kind) {
            case ALL -> 0;
            case MOD -> 1;
            case TAG, MATERIAL -> 2;
            case BLOCK -> 3;
        };
    }

    private static int parseSchemaVersion(JsonObject root, List<String> errors) {
        if (!root.has("schema_version")) {
            errors.add("$.schema_version: required integer field missing (expected " + SCHEMA_VERSION + ")");
            return SCHEMA_VERSION;
        }
        JsonElement el = root.get("schema_version");
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            errors.add("$.schema_version: must be integer " + SCHEMA_VERSION + ", got " + el);
            return SCHEMA_VERSION;
        }
        double d = el.getAsDouble();
        int v = el.getAsInt();
        if (d != v || v != SCHEMA_VERSION) {
            errors.add("$.schema_version: unsupported schema version " + el + " (supported version: " + SCHEMA_VERSION + ")");
        }
        return v;
    }

    private static List<Rule> parseRules(JsonObject root, List<String> errors) {
        if (!root.has("rules")) {
            return List.of();
        }
        JsonElement el = root.get("rules");
        if (!el.isJsonArray()) {
            errors.add("$.rules: must be a JSON array");
            return List.of();
        }
        JsonArray array = el.getAsJsonArray();
        List<Rule> result = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            String path = "$.rules[" + i + "]";
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                errors.add(path + ": must be a JSON object");
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            checkUnknownKeys(obj, path, RULE_KEYS, errors);

            String target = parseTargetString(obj, path, errors);
            TargetKind kind = null;
            String value = null;
            Identifier identifier = null;
            TagKey<Block> tagKey = null;
            if (target != null) {
                if ("*".equals(target)) {
                    kind = TargetKind.ALL;
                } else if (target.startsWith("@")) {
                    String ns = target.substring(1);
                    if (!NAMESPACE_PATTERN.matcher(ns).matches()) {
                        errors.add(path + ".target: invalid mod selector '" + target + "'");
                    } else {
                        kind = TargetKind.MOD;
                        value = ns;
                    }
                } else if (target.startsWith("#")) {
                    String rawTag = target.substring(1);
                    Identifier tagId = rawTag.contains(":") ? Identifier.tryParse(rawTag) : null;
                    if (tagId == null) {
                        errors.add(path + ".target: invalid tag selector '" + target + "' (expected e.g. '#c:ores/tin')");
                    } else {
                        kind = TargetKind.TAG;
                        identifier = tagId;
                        tagKey = TagKey.create(Registries.BLOCK, tagId);
                    }
                } else if (target.contains(":")) {
                    Identifier blockId = Identifier.tryParse(target);
                    if (blockId == null) {
                        errors.add(path + ".target: invalid block identifier '" + target + "'");
                    } else {
                        kind = TargetKind.BLOCK;
                        identifier = blockId;
                    }
                } else if (MATERIAL_PATTERN.matcher(target).matches()) {
                    kind = TargetKind.MATERIAL;
                    value = target;
                    tagKey = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "ores/" + target));
                } else {
                    errors.add(path + ".target: invalid selector '" + target
                        + "' (use material name like 'tin', block ID, '#namespace:tag', '@modid', or '*')");
                }
            }

            Boolean enabled = parseOptionalBoolean(obj, "enabled", path, errors);
            Double countMultiplier = parseOptionalMultiplier(obj, path, errors);
            Integer minY = parseOptionalInt(obj, "min_y", path, errors);
            Integer maxY = parseOptionalInt(obj, "max_y", path, errors);
            if (minY != null && maxY != null && minY > maxY) {
                errors.add(path + ": min_y (" + minY + ") must not be greater than max_y (" + maxY + ")");
            }
            Set<Identifier> dimensions = parseDimensionSet(obj, "dimensions", path, errors);
            Set<Identifier> excludeDimensions = parseDimensionSet(obj, "exclude_dimensions", path, errors);

            if (kind != null) {
                result.add(new Rule(target, kind, value, identifier, tagKey, enabled, countMultiplier,
                    minY, maxY, dimensions, excludeDimensions));
            }
        }
        return List.copyOf(result);
    }

    private static @Nullable String parseTargetString(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("target")) {
            errors.add(path + ".target: required selector string missing");
            return null;
        }
        JsonElement el = obj.get("target");
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString() || el.getAsString().isBlank()) {
            errors.add(path + ".target: must be a non-empty string");
            return null;
        }
        return el.getAsString().trim();
    }

    private static @Nullable Boolean parseOptionalBoolean(JsonObject obj, String key, String path, List<String> errors) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            errors.add(path + "." + key + ": must be a boolean");
            return null;
        }
        return el.getAsBoolean();
    }

    private static @Nullable Double parseOptionalMultiplier(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("count_multiplier") || obj.get("count_multiplier").isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get("count_multiplier");
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            errors.add(path + ".count_multiplier: must be a number between 0.0 and " + MAX_COUNT_MULTIPLIER);
            return null;
        }
        double value = el.getAsDouble();
        if (!Double.isFinite(value) || value < 0.0 || value > MAX_COUNT_MULTIPLIER) {
            errors.add(path + ".count_multiplier: must be between 0.0 and " + MAX_COUNT_MULTIPLIER + ", got " + el);
            return null;
        }
        return value;
    }

    private static @Nullable Integer parseOptionalInt(JsonObject obj, String key, String path, List<String> errors) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            errors.add(path + "." + key + ": must be an integer");
            return null;
        }
        double d = el.getAsDouble();
        int v = el.getAsInt();
        if (d != v || v < -2048 || v > 2048) {
            errors.add(path + "." + key + ": must be an integer between -2048 and 2048, got " + el);
            return null;
        }
        return v;
    }

    private static Set<Identifier> parseDimensionSet(JsonObject obj, String key, String path, List<String> errors) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return Set.of();
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonArray()) {
            errors.add(path + "." + key + ": must be a JSON array of dimension identifiers");
            return Set.of();
        }
        Set<Identifier> ids = new TreeSet<>(Comparator.comparing(Identifier::toString));
        JsonArray arr = el.getAsJsonArray();
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            String itemPath = path + "." + key + "[" + i + "]";
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                errors.add(itemPath + ": must be a string");
                continue;
            }
            String raw = item.getAsString();
            Identifier id = raw.contains(":") ? Identifier.tryParse(raw) : null;
            if (id == null) {
                errors.add(itemPath + ": invalid dimension identifier '" + raw + "' (expected e.g. 'minecraft:overworld')");
            } else {
                ids.add(id);
            }
        }
        return Set.copyOf(ids);
    }

    private static void checkUnknownKeys(JsonObject obj, String path, Set<String> allowed, List<String> errors) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                errors.add(path + "." + key + ": unknown field (allowed: "
                    + allowed.stream().sorted().collect(Collectors.joining(", ")) + ")");
            }
        }
    }

    private static void writeDiagnostics(@Nullable Path diagnosticsPath, String source, List<String> errors) {
        if (diagnosticsPath == null) {
            return;
        }
        try {
            Path parent = diagnosticsPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("schema_version", SCHEMA_VERSION);
            payload.put("status", "invalid_worldgen_configuration");
            payload.put("source", source);
            payload.put("error_count", errors.size());
            payload.put("errors", errors);
            Files.writeString(diagnosticsPath, PRETTY_GSON.toJson(payload) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOGGER.warn("Unable to write ReSource worldgen diagnostics to {}", diagnosticsPath, ex);
        }
    }
}
