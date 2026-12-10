package dev.latrox.resourceunified.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.ReSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Versioned, deterministic pack-author configuration loaded before registry freeze.
 * Schema version 1 supports declaring additional materials/forms and configuring effective
 * supplier preference, missing-provider policy, component compatibility, and gameplay uses.
 */
public final class PackConfig {
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_DECLARED_SUMMARY_CHARS = 512;
    public static final String CONFIG_RELATIVE_PATH = "resourceunified/pack.json";
    public static final String CONFIG_PROPERTY = "resourceunified.packConfig";
    public static final String DIAGNOSTICS_FILENAME = "resourceunified-pack-diagnostics.json";
    public static final String REPORT_FILENAME = "resourceunified-pack-report.json";
    public static final Identifier MAX_STACK_SIZE_COMPONENT =
        Identifier.fromNamespaceAndPath("minecraft", "max_stack_size");

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final Pattern PROFILE_ID_PATTERN = Pattern.compile("[a-z0-9._-]{1,64}");
    private static final Pattern MATERIAL_ID_PATTERN = Pattern.compile("[a-z][a-z0-9_]{0,47}");
    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("#?[0-9a-fA-F]{6}");

    private static final Set<String> ROOT_KEYS = Set.of(
        "schema_version", "profile_id", "require_client_config_match", "unification_mode",
        "unify_single_provider_ores", "protected_mods", "protected_recipes", "emi",
        "defaults", "materials", "selections", "recipe_adapters");
    private static final Set<String> DEFAULTS_KEYS = Set.of(
        "supplier_preference", "missing_provider", "uses", "allowed_stack_components", "ignored_prototype_components",
        "deduplicate_recipes");
    private static final Set<String> EMI_KEYS = Set.of(
        "hide_replaced_items", "canonicalize_slots", "search_aliases", "worldgen_pages");
    private static final Set<String> MATERIAL_KEYS = Set.of(
        "id", "display_name", "forms", "mining_tier", "light_level", "color", "recipes");
    private static final Set<String> RECIPE_KEYS = Set.of("smelting", "blasting", "packing", "unpacking");
    private static final Set<String> SELECTION_KEYS = Set.of(
        "material", "form", "tag", "supplier_preference", "candidates", "fallback", "missing_provider",
        "uses", "extra_items", "exclude_items", "exclude_recipes", "allowed_stack_components",
        "ignored_prototype_components");
    private static final Set<String> RECIPE_ADAPTER_KEYS = Set.of(
        "recipe_type", "item_result_paths", "ingredient_paths", "counted_ingredient_paths");
    private static final Pattern RESULT_PATH_PATTERN = Pattern.compile("[a-zA-Z0-9_-]+(\\[\\])?(\\.[a-zA-Z0-9_-]+(\\[\\])?)*");

    public static final Set<String> DEFAULT_PROTECTED_MODS = Set.of();
    public static final Set<Identifier> DEFAULT_PROTECTED_RECIPES = Set.of();
    public static final Set<Identifier> DEFAULT_ALLOWED_STACK_COMPONENTS = Set.of(
        Identifier.fromNamespaceAndPath("minecraft", "custom_name"),
        Identifier.fromNamespaceAndPath("minecraft", "lore"));

    public enum UnificationMode {
        AUTO_WITH_OVERRIDES("auto_with_overrides"),
        EXPLICIT_ONLY("explicit_only");

        private final String key;

        UnificationMode(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static @Nullable UnificationMode byKey(String value) {
            for (UnificationMode mode : values()) {
                if (mode.key.equals(value)) {
                    return mode;
                }
            }
            return null;
        }
    }

    public enum MissingProviderPolicy {
        FALLBACK("fallback"),
        WARN("warn"),
        KEEP_ORIGINAL("keep_original"),
        FAIL("fail");

        private final String key;

        MissingProviderPolicy(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static @Nullable MissingProviderPolicy byKey(String value) {
            for (MissingProviderPolicy policy : values()) {
                if (policy.key.equals(value)) {
                    return policy;
                }
            }
            return null;
        }
    }

    public enum GameplayUse {
        RECIPES("recipes"),
        LOOT("loot"),
        PICKUP("pickup"),
        INVENTORY("inventory");

        private final String key;

        GameplayUse(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public static @Nullable GameplayUse byKey(String value) {
            for (GameplayUse use : values()) {
                if (use.key.equals(value)) {
                    return use;
                }
            }
            return null;
        }
    }

    public enum MiningTier {
        NONE("none", null),
        STONE("stone", "needs_stone_tool"),
        IRON("iron", "needs_iron_tool"),
        DIAMOND("diamond", "needs_diamond_tool");

        private final String key;
        private final @Nullable String blockTagPath;

        MiningTier(String key, @Nullable String blockTagPath) {
            this.key = key;
            this.blockTagPath = blockTagPath;
        }

        public String key() {
            return key;
        }

        public @Nullable String blockTagPath() {
            return blockTagPath;
        }

        public static @Nullable MiningTier byKey(String value) {
            for (MiningTier tier : values()) {
                if (tier.key.equals(value)) {
                    return tier;
                }
            }
            return null;
        }
    }

    public record RecipeOptions(boolean smelting, boolean blasting, boolean packing, boolean unpacking) {
        public static final RecipeOptions ALL = new RecipeOptions(true, true, true, true);
    }

    public record MaterialDeclaration(
        String id,
        String displayName,
        List<MaterialForm> forms,
        MiningTier miningTier,
        int lightLevel,
        @Nullable Integer colorRgb,
        RecipeOptions recipes
    ) {
        public boolean hasForm(MaterialForm form) {
            return forms.contains(form);
        }
    }

    public record SupplierSpec(String raw, @Nullable Identifier explicitItemId, @Nullable String namespace) {
        public boolean isExplicitItem() {
            return explicitItemId != null;
        }

        public String targetNamespace() {
            return explicitItemId != null ? explicitItemId.getNamespace() : namespace;
        }
    }

    public record EmiOptions(
        boolean hideReplacedItems,
        boolean canonicalizeSlots,
        boolean searchAliases,
        boolean worldgenPages
    ) {
        public static final EmiOptions DEFAULT = new EmiOptions(true, true, true, true);

        public EmiOptions(boolean hideReplacedItems, boolean canonicalizeSlots) {
            this(hideReplacedItems, canonicalizeSlots, true, true);
        }
    }

    public record Defaults(
        List<SupplierSpec> supplierPreference,
        MissingProviderPolicy missingProvider,
        Set<GameplayUse> uses,
        Set<Identifier> allowedStackComponents,
        Set<Identifier> ignoredPrototypeComponents,
        boolean deduplicateRecipes
    ) {
        public static final Defaults BASE = new Defaults(
            List.of(new SupplierSpec(ReSource.ID, null, ReSource.ID)),
            MissingProviderPolicy.FALLBACK,
            Set.of(GameplayUse.RECIPES, GameplayUse.LOOT, GameplayUse.PICKUP, GameplayUse.INVENTORY),
            DEFAULT_ALLOWED_STACK_COMPONENTS,
            Set.of(),
            true);
    }

    public record SelectionRule(
        String material,
        String formKey,
        @Nullable MaterialForm knownForm,
        Identifier tag,
        List<SupplierSpec> supplierPreference,
        Map<String, Identifier> candidates,
        @Nullable Identifier fallback,
        MissingProviderPolicy missingProvider,
        Set<GameplayUse> uses,
        Set<Identifier> extraItems,
        Set<Identifier> excludeItems,
        Set<Identifier> excludeRecipes,
        Set<Identifier> allowedStackComponents,
        Set<Identifier> ignoredPrototypeComponents
    ) {
        public String ruleKey() {
            return material + "/" + formKey;
        }

        public @Nullable Identifier defaultResourceUnifiedId() {
            return knownForm != null ? knownForm.defaultId(material) : null;
        }
    }

    public record RecipeAdapterDeclaration(
        Identifier recipeType,
        List<String> itemResultPaths,
        List<String> ingredientPaths,
        List<String> countedIngredientPaths
    ) {
        public RecipeAdapterDeclaration(Identifier recipeType, List<String> itemResultPaths) {
            this(recipeType, itemResultPaths, List.of(), List.of());
        }
    }

    public record IdentitySnapshot(
        int schemaVersion,
        String profileId,
        boolean requireClientConfigMatch,
        String registryFingerprint,
        String configFingerprint,
        String declaredSummary
    ) {
        public String shortRegistryFingerprint() {
            return registryFingerprint.substring(0, Math.min(12, registryFingerprint.length()));
        }

        public String shortConfigFingerprint() {
            return configFingerprint.substring(0, Math.min(12, configFingerprint.length()));
        }
    }

    public static final PackConfig DEFAULT = new PackConfig(
        true,
        SCHEMA_VERSION,
        "default",
        false,
        null,
        UnificationMode.AUTO_WITH_OVERRIDES,
        false,
        DEFAULT_PROTECTED_MODS,
        DEFAULT_PROTECTED_RECIPES,
        EmiOptions.DEFAULT,
        Defaults.BASE,
        List.of(),
        List.of(),
        List.of());

    private static volatile PackConfig active = DEFAULT;

    public static PackConfig active() {
        return active;
    }

    public static void setActive(PackConfig config) {
        active = config == null ? DEFAULT : config;
    }

    private final boolean defaultProfile;
    private final int schemaVersion;
    private final String profileId;
    private final boolean requireClientConfigMatch;
    private final @Nullable String sourceLabel;
    private final UnificationMode unificationMode;
    private final boolean unifySingleProviderOres;
    private final Set<String> protectedMods;
    private final Set<Identifier> protectedRecipes;
    private final EmiOptions emi;
    private final Defaults defaults;
    private final List<MaterialDeclaration> materials;
    private final List<SelectionRule> selections;
    private final List<RecipeAdapterDeclaration> recipeAdapters;
    private final IdentitySnapshot identity;

    private PackConfig(boolean defaultProfile, int schemaVersion, String profileId, boolean requireClientConfigMatch,
                       @Nullable String sourceLabel, UnificationMode unificationMode, boolean unifySingleProviderOres,
                       Set<String> protectedMods, Set<Identifier> protectedRecipes,
                       EmiOptions emi, Defaults defaults, List<MaterialDeclaration> materials,
                       List<SelectionRule> selections, List<RecipeAdapterDeclaration> recipeAdapters) {
        this.defaultProfile = defaultProfile;
        this.schemaVersion = schemaVersion;
        this.profileId = profileId;
        this.requireClientConfigMatch = requireClientConfigMatch;
        this.sourceLabel = sourceLabel;
        this.unificationMode = unificationMode;
        this.unifySingleProviderOres = unifySingleProviderOres;
        this.protectedMods = Set.copyOf(protectedMods);
        this.protectedRecipes = Set.copyOf(protectedRecipes);
        this.emi = emi;
        this.defaults = defaults;
        this.materials = List.copyOf(materials);
        this.selections = List.copyOf(selections);
        this.recipeAdapters = List.copyOf(recipeAdapters);
        this.identity = computeIdentity();
    }

    public static Path resolveConfigPath(Path configDir) {
        String override = System.getProperty(CONFIG_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return configDir.resolve(CONFIG_RELATIVE_PATH);
    }

    public static PackConfig loadFromConfigDir(Path configDir, Path logsDir, Set<String> existingBuiltInPaths) {
        String override = System.getProperty(CONFIG_PROPERTY);
        boolean explicitOverride = override != null && !override.isBlank();
        Path configPath = explicitOverride ? Path.of(override) : configDir.resolve(CONFIG_RELATIVE_PATH);
        Path diagnosticsPath = logsDir.resolve(DIAGNOSTICS_FILENAME);
        return load(configPath, explicitOverride, existingBuiltInPaths, diagnosticsPath);
    }

    public static PackConfig load(Path configPath, boolean mustExist, Set<String> existingBuiltInPaths,
                                  @Nullable Path diagnosticsPath) {
        if (!Files.exists(configPath)) {
            if (mustExist) {
                var errors = List.of("Configured ReSource pack file does not exist: " + configPath.toAbsolutePath());
                writeDiagnostics(diagnosticsPath, configPath.toString(), errors);
                throw new PackValidationException("ReSource pack configuration missing (" + configPath + ")", errors);
            }
            return DEFAULT;
        }
        String raw;
        try {
            raw = Files.readString(configPath, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            var errors = List.of("Unable to read " + configPath + ": " + ex.getMessage());
            writeDiagnostics(diagnosticsPath, configPath.toString(), errors);
            throw new PackValidationException("Failed to read ReSource pack configuration", errors);
        }
        try {
            PackConfig config = parse(raw, configPath.toString(), existingBuiltInPaths);
            if (diagnosticsPath != null) {
                Files.deleteIfExists(diagnosticsPath);
            }
            LOGGER.info("ReSource loaded pack configuration '{}' (schema v{}, {} custom material(s), {} selection(s), registry fp={}, config fp={})",
                config.profileId(), config.schemaVersion(), config.materials().size(), config.selections().size(),
                config.identity().shortRegistryFingerprint(), config.identity().shortConfigFingerprint());
            return config;
        } catch (PackValidationException ex) {
            writeDiagnostics(diagnosticsPath, configPath.toString(), ex.diagnostics());
            throw ex;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to manage diagnostics file " + diagnosticsPath, ex);
        }
    }

    public static PackConfig parse(String jsonText, String sourceLabel, Set<String> existingBuiltInPaths) {
        List<String> errors = new ArrayList<>();
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(jsonText);
        } catch (JsonParseException ex) {
            throw new PackValidationException("Malformed JSON in ReSource pack configuration (" + sourceLabel + ")",
                List.of("JSON syntax error: " + ex.getMessage()));
        }
        if (!parsed.isJsonObject()) {
            throw new PackValidationException("Invalid ReSource pack configuration (" + sourceLabel + ")",
                List.of("Root value must be a JSON object"));
        }
        JsonObject root = parsed.getAsJsonObject();
        checkUnknownKeys(root, "$", ROOT_KEYS, errors);

        int version = parseSchemaVersion(root, errors);
        String profileId = parseProfileId(root, errors);
        boolean requireClientMatch = parseOptionalBoolean(root, "require_client_config_match", "$", true, errors);
        UnificationMode unificationMode = parseUnificationMode(root, errors);
        boolean unifySingleProviderOres = parseOptionalBoolean(root, "unify_single_provider_ores", "$", false, errors);
        Set<String> protectedMods = parseProtectedMods(root, errors);
        Set<Identifier> protectedRecipes = parseProtectedRecipes(root, errors);
        EmiOptions emi = parseEmiOptions(root, errors);
        Defaults defaults = parseDefaults(root, errors);

        List<MaterialDeclaration> materials = parseMaterials(root, existingBuiltInPaths, errors);
        List<SelectionRule> selections = parseSelections(root, defaults, errors);
        List<RecipeAdapterDeclaration> recipeAdapters = parseRecipeAdapters(root, errors);

        if (!errors.isEmpty()) {
            throw new PackValidationException(
                "Invalid ReSource pack configuration (" + sourceLabel + ") — " + errors.size() + " validation error(s):",
                errors);
        }
        return new PackConfig(false, version, profileId, requireClientMatch, sourceLabel,
            unificationMode, unifySingleProviderOres, protectedMods, protectedRecipes, emi, defaults, materials, selections, recipeAdapters);
    }

    public boolean isDefault() {
        return defaultProfile;
    }

    public int schemaVersion() {
        return schemaVersion;
    }

    public String profileId() {
        return profileId;
    }

    public boolean requireClientConfigMatch() {
        return requireClientConfigMatch;
    }

    public @Nullable String sourceLabel() {
        return sourceLabel;
    }

    public UnificationMode unificationMode() {
        return unificationMode;
    }

    public boolean unifySingleProviderOres() {
        return unifySingleProviderOres;
    }

    public Set<String> protectedMods() {
        return protectedMods;
    }

    public Set<Identifier> protectedRecipes() {
        return protectedRecipes;
    }

    public EmiOptions emi() {
        return emi;
    }

    /** Vanilla ({@code minecraft}) is always protected, alongside any configured {@code protected_mods}. */
    public boolean isProtectedMod(@Nullable String namespace) {
        return namespace != null && ("minecraft".equals(namespace) || protectedMods.contains(namespace));
    }

    public static boolean isProtectedNamespace(@Nullable String namespace) {
        return active.isProtectedMod(namespace);
    }

    public static boolean isProtectedId(@Nullable String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        int sep = id.indexOf(':');
        return isProtectedNamespace(sep > 0 ? id.substring(0, sep) : "minecraft");
    }

    public Defaults defaults() {
        return defaults;
    }

    public List<MaterialDeclaration> materials() {
        return materials;
    }

    public List<SelectionRule> selections() {
        return selections;
    }

    public List<RecipeAdapterDeclaration> recipeAdapters() {
        return recipeAdapters;
    }

    public IdentitySnapshot identity() {
        return identity;
    }

    public boolean hasCustomMaterials() {
        return !materials.isEmpty();
    }

    public boolean hasUse(GameplayUse use) {
        for (SelectionRule rule : selections) {
            if (rule.uses().contains(use)) {
                return true;
            }
        }
        return false;
    }

    private IdentitySnapshot computeIdentity() {
        StringBuilder reg = new StringBuilder();
        reg.append("v=").append(schemaVersion).append('\n');
        for (MaterialDeclaration material : materials) {
            reg.append("mat=").append(material.id())
                .append("|tier=").append(material.miningTier().key())
                .append("|light=").append(material.lightLevel())
                .append("|forms=");
            for (MaterialForm form : material.forms()) {
                reg.append(form.key()).append(':').append(form.registryPath(material.id())).append(',');
            }
            reg.append('\n');
        }
        String registryFp = sha256Hex(reg.toString());

        StringBuilder cfg = new StringBuilder();
        cfg.append("v=").append(schemaVersion)
            .append("|profile=").append(profileId)
            .append("|strict=").append(requireClientConfigMatch)
            .append("|reg=").append(registryFp)
            .append('\n');
        cfg.append("def|pref=").append(defaults.supplierPreference().stream().map(SupplierSpec::raw).collect(Collectors.joining(",")))
            .append("|miss=").append(defaults.missingProvider().key())
            .append("|uses=").append(defaults.uses().stream().map(GameplayUse::key).sorted().collect(Collectors.joining(",")))
            .append("|allowComp=").append(defaults.allowedStackComponents().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
            .append("|ignoreProto=").append(defaults.ignoredPrototypeComponents().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
            .append('\n');
        for (MaterialDeclaration material : materials) {
            cfg.append("matcfg=").append(material.id())
                .append("|name=").append(material.displayName())
                .append("|tier=").append(material.miningTier().key())
                .append("|light=").append(material.lightLevel())
                .append("|color=").append(material.colorRgb() == null ? "" : String.format(Locale.ROOT, "%06x", material.colorRgb()))
                .append("|forms=").append(material.forms().stream().map(MaterialForm::key).collect(Collectors.joining(",")))
                .append("|recipes=").append(material.recipes().smelting()).append(',')
                .append(material.recipes().blasting()).append(',')
                .append(material.recipes().packing()).append(',')
                .append(material.recipes().unpacking())
                .append('\n');
        }
        for (SelectionRule rule : selections) {
            cfg.append("sel=").append(rule.ruleKey())
                .append("|tag=").append(rule.tag())
                .append("|pref=").append(rule.supplierPreference().stream().map(SupplierSpec::raw).collect(Collectors.joining(",")))
                .append("|cand=").append(rule.candidates().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(",")))
                .append("|fb=").append(rule.fallback() == null ? "" : rule.fallback())
                .append("|miss=").append(rule.missingProvider().key())
                .append("|uses=").append(rule.uses().stream().map(GameplayUse::key).sorted().collect(Collectors.joining(",")))
                .append("|extra=").append(rule.extraItems().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append("|excl=").append(rule.excludeItems().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append("|exclRec=").append(rule.excludeRecipes().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append("|allowComp=").append(rule.allowedStackComponents().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append("|ignoreProto=").append(rule.ignoredPrototypeComponents().stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append('\n');
        }
        for (RecipeAdapterDeclaration adapter : recipeAdapters) {
            cfg.append("adapter=").append(adapter.recipeType())
                .append("|paths=").append(String.join(",", adapter.itemResultPaths()));
            if (!adapter.ingredientPaths().isEmpty()) {
                cfg.append("|in=").append(String.join(",", adapter.ingredientPaths()));
            }
            if (!adapter.countedIngredientPaths().isEmpty()) {
                cfg.append("|cin=").append(String.join(",", adapter.countedIngredientPaths()));
            }
            cfg.append('\n');
        }
        if (unificationMode != UnificationMode.AUTO_WITH_OVERRIDES) {
            cfg.append("mode=").append(unificationMode.key()).append('\n');
        }
        if (unifySingleProviderOres) {
            cfg.append("singleOres=true\n");
        }
        if (!protectedMods.equals(DEFAULT_PROTECTED_MODS)) {
            cfg.append("protected=").append(protectedMods.stream().sorted().collect(Collectors.joining(","))).append('\n');
        }
        if (!protectedRecipes.isEmpty()) {
            cfg.append("protectedRecipes=")
                .append(protectedRecipes.stream().map(Identifier::toString).sorted().collect(Collectors.joining(",")))
                .append('\n');
        }
        if (!defaults.deduplicateRecipes()) {
            cfg.append("dedup=false\n");
        }
        // Client-only viewer options (emi.*) intentionally do not affect the multiplayer
        // configFingerprint so players can customize local EMI/JEI display without server kicks.
        String configFp = sha256Hex(cfg.toString());
        String summary = formatDeclaredSummary(materials, MAX_DECLARED_SUMMARY_CHARS);
        return new IdentitySnapshot(schemaVersion, profileId, requireClientConfigMatch, registryFp, configFp, summary);
    }

    static String formatDeclaredSummary(List<MaterialDeclaration> materials, int maxChars) {
        if (materials.isEmpty()) {
            return "<none>";
        }
        StringBuilder out = new StringBuilder();
        int total = materials.size();
        for (int i = 0; i < total; i++) {
            MaterialDeclaration material = materials.get(i);
            String entry = material.id() + "("
                + material.forms().stream().map(MaterialForm::key).collect(Collectors.joining(",")) + ")";
            int remainingAfterThis = total - i - 1;
            String suffixIfMore = remainingAfterThis > 0
                ? "; ... (+" + remainingAfterThis + " more material" + (remainingAfterThis == 1 ? "" : "s") + ")"
                : "";
            String prefix = out.isEmpty() ? "" : "; ";
            if (out.length() + prefix.length() + entry.length() + suffixIfMore.length() <= maxChars) {
                out.append(prefix).append(entry);
            } else {
                int remainingFromHere = total - i;
                String overflow = (out.isEmpty() ? "" : "; ")
                    + "... (+" + remainingFromHere + " more material" + (remainingFromHere == 1 ? "" : "s") + ")";
                if (out.isEmpty()) {
                    String compact = material.id() + "(" + material.forms().size() + " forms)"
                        + (remainingAfterThis > 0 ? "; ... (+" + remainingAfterThis + " more)" : "");
                    return compact.length() <= maxChars ? compact : compact.substring(0, maxChars - 3) + "...";
                }
                if (out.length() + overflow.length() <= maxChars) {
                    out.append(overflow);
                }
                break;
            }
        }
        return out.toString();
    }

    private static int parseSchemaVersion(JsonObject root, List<String> errors) {
        if (!root.has("schema_version")) {
            errors.add("$.schema_version: required integer field missing (expected " + SCHEMA_VERSION + ")");
            return SCHEMA_VERSION;
        }
        JsonElement element = root.get("schema_version");
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            errors.add("$.schema_version: must be integer " + SCHEMA_VERSION + ", got " + element);
            return SCHEMA_VERSION;
        }
        double numeric = element.getAsDouble();
        int version = element.getAsInt();
        if (numeric != version || version != SCHEMA_VERSION) {
            errors.add("$.schema_version: unsupported schema version " + element
                + " (supported version: " + SCHEMA_VERSION + ")");
        }
        return version;
    }

    private static String parseProfileId(JsonObject root, List<String> errors) {
        if (!root.has("profile_id")) {
            return "custom";
        }
        String value = expectString(root.get("profile_id"), "$.profile_id", errors);
        if (value == null) {
            return "custom";
        }
        if (!PROFILE_ID_PATTERN.matcher(value).matches()) {
            errors.add("$.profile_id: must match [a-z0-9._-]{1,64}, got '" + value + "'");
        }
        return value;
    }

    private static Defaults parseDefaults(JsonObject root, List<String> errors) {
        if (!root.has("defaults")) {
            return Defaults.BASE;
        }
        JsonElement element = root.get("defaults");
        if (!element.isJsonObject()) {
            errors.add("$.defaults: must be a JSON object");
            return Defaults.BASE;
        }
        JsonObject obj = element.getAsJsonObject();
        checkUnknownKeys(obj, "$.defaults", DEFAULTS_KEYS, errors);

        List<SupplierSpec> preference = obj.has("supplier_preference")
            ? parseSupplierList(obj.get("supplier_preference"), "$.defaults.supplier_preference", false, errors)
            : Defaults.BASE.supplierPreference();
        MissingProviderPolicy policy = parseMissingProviderPolicy(
            obj, "missing_provider", "$.defaults", Defaults.BASE.missingProvider(), errors);
        Set<GameplayUse> uses = obj.has("uses")
            ? parseUses(obj.get("uses"), "$.defaults.uses", errors)
            : Defaults.BASE.uses();
        Set<Identifier> allowedComponents = obj.has("allowed_stack_components")
            ? parseComponentIdSet(obj.get("allowed_stack_components"), "$.defaults.allowed_stack_components", errors)
            : Defaults.BASE.allowedStackComponents();
        Set<Identifier> ignoredProto = obj.has("ignored_prototype_components")
            ? parseComponentIdSet(obj.get("ignored_prototype_components"), "$.defaults.ignored_prototype_components", errors)
            : Defaults.BASE.ignoredPrototypeComponents();
        boolean deduplicateRecipes = parseOptionalBoolean(obj, "deduplicate_recipes", "$.defaults",
            Defaults.BASE.deduplicateRecipes(), errors);
        return new Defaults(preference, policy, uses, allowedComponents, ignoredProto, deduplicateRecipes);
    }

    private static UnificationMode parseUnificationMode(JsonObject root, List<String> errors) {
        if (!root.has("unification_mode")) {
            return UnificationMode.AUTO_WITH_OVERRIDES;
        }
        String raw = expectString(root.get("unification_mode"), "$.unification_mode", errors);
        if (raw == null) {
            return UnificationMode.AUTO_WITH_OVERRIDES;
        }
        UnificationMode mode = UnificationMode.byKey(raw.toLowerCase(Locale.ROOT));
        if (mode == null) {
            errors.add("$.unification_mode: unknown mode '" + raw
                + "' (allowed: auto_with_overrides, explicit_only)");
            return UnificationMode.AUTO_WITH_OVERRIDES;
        }
        return mode;
    }

    private static Set<String> parseProtectedMods(JsonObject root, List<String> errors) {
        if (!root.has("protected_mods")) {
            return DEFAULT_PROTECTED_MODS;
        }
        JsonElement element = root.get("protected_mods");
        if (!element.isJsonArray()) {
            errors.add("$.protected_mods: must be a JSON array of mod namespaces");
            return DEFAULT_PROTECTED_MODS;
        }
        Set<String> result = new TreeSet<>();
        JsonArray arr = element.getAsJsonArray();
        for (int i = 0; i < arr.size(); i++) {
            String value = expectString(arr.get(i), "$.protected_mods[" + i + "]", errors);
            if (value == null) {
                continue;
            }
            if (!NAMESPACE_PATTERN.matcher(value).matches()) {
                errors.add("$.protected_mods[" + i + "]: invalid mod namespace '" + value + "'");
                continue;
            }
            if (ReSource.ID.equals(value)) {
                errors.add("$.protected_mods[" + i + "]: cannot protect '" + ReSource.ID + "'");
                continue;
            }
            if (!"minecraft".equals(value)) {
                result.add(value);
            }
        }
        return Set.copyOf(result);
    }

    private static Set<Identifier> parseProtectedRecipes(JsonObject root, List<String> errors) {
        if (!root.has("protected_recipes")) {
            return DEFAULT_PROTECTED_RECIPES;
        }
        return Set.copyOf(parseIdentifierSet(root.get("protected_recipes"), "$.protected_recipes", errors));
    }

    private static EmiOptions parseEmiOptions(JsonObject root, List<String> errors) {
        if (!root.has("emi")) {
            return EmiOptions.DEFAULT;
        }
        JsonElement element = root.get("emi");
        if (!element.isJsonObject()) {
            errors.add("$.emi: must be a JSON object");
            return EmiOptions.DEFAULT;
        }
        JsonObject obj = element.getAsJsonObject();
        checkUnknownKeys(obj, "$.emi", EMI_KEYS, errors);
        boolean hideReplaced = parseOptionalBoolean(obj, "hide_replaced_items", "$.emi",
            EmiOptions.DEFAULT.hideReplacedItems(), errors);
        boolean canonicalizeSlots = parseOptionalBoolean(obj, "canonicalize_slots", "$.emi",
            EmiOptions.DEFAULT.canonicalizeSlots(), errors);
        boolean searchAliases = parseOptionalBoolean(obj, "search_aliases", "$.emi",
            EmiOptions.DEFAULT.searchAliases(), errors);
        boolean worldgenPages = parseOptionalBoolean(obj, "worldgen_pages", "$.emi",
            EmiOptions.DEFAULT.worldgenPages(), errors);
        return new EmiOptions(hideReplaced, canonicalizeSlots, searchAliases, worldgenPages);
    }

    private static List<MaterialDeclaration> parseMaterials(JsonObject root, Set<String> existingBuiltInPaths,
                                                            List<String> errors) {
        if (!root.has("materials")) {
            return List.of();
        }
        JsonElement element = root.get("materials");
        if (!element.isJsonArray()) {
            errors.add("$.materials: must be a JSON array");
            return List.of();
        }
        JsonArray array = element.getAsJsonArray();
        Map<String, MaterialDeclaration> byId = new TreeMap<>();
        Set<String> declaredPaths = new TreeSet<>();

        for (int i = 0; i < array.size(); i++) {
            String path = "$.materials[" + i + "]";
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                errors.add(path + ": must be a JSON object");
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            checkUnknownKeys(obj, path, MATERIAL_KEYS, errors);

            String id = requireString(obj, "id", path, errors);
            if (id != null) {
                if (!MATERIAL_ID_PATTERN.matcher(id).matches()) {
                    errors.add(path + ".id: must match [a-z][a-z0-9_]{0,47}, got '" + id + "'");
                    id = null;
                } else if (byId.containsKey(id)) {
                    errors.add(path + ".id: duplicate material declaration '" + id + "'");
                    id = null;
                }
            }

            String displayName;
            if (obj.has("display_name")) {
                String provided = expectString(obj.get("display_name"), path + ".display_name", errors);
                if (provided != null && provided.isBlank()) {
                    errors.add(path + ".display_name: must not be blank");
                    displayName = id != null ? defaultDisplayName(id) : "";
                } else {
                    displayName = provided != null ? provided : (id != null ? defaultDisplayName(id) : "");
                }
            } else {
                displayName = id != null ? defaultDisplayName(id) : "";
            }

            List<MaterialForm> forms = parseMaterialForms(obj, path, id, existingBuiltInPaths, declaredPaths, errors);
            MiningTier miningTier = parseMiningTier(obj, path, errors);
            int lightLevel = parseLightLevel(obj, path, errors);
            Integer colorRgb = parseOptionalColor(obj, path, errors);
            RecipeOptions recipes = parseRecipeOptions(obj, path, errors);

            if (id != null && !forms.isEmpty()) {
                byId.put(id, new MaterialDeclaration(id, displayName, forms, miningTier, lightLevel, colorRgb, recipes));
            }
        }
        return List.copyOf(byId.values());
    }

    private static List<MaterialForm> parseMaterialForms(JsonObject obj, String path, @Nullable String materialId,
                                                         Set<String> existingBuiltInPaths, Set<String> declaredPaths,
                                                         List<String> errors) {
        if (!obj.has("forms")) {
            errors.add(path + ".forms: required non-empty array of form names (" + MaterialForm.validKeysSummary() + ")");
            return List.of();
        }
        JsonElement element = obj.get("forms");
        if (!element.isJsonArray()) {
            errors.add(path + ".forms: must be a JSON array");
            return List.of();
        }
        JsonArray array = element.getAsJsonArray();
        if (array.isEmpty()) {
            errors.add(path + ".forms: must declare at least one form");
            return List.of();
        }
        EnumSet<MaterialForm> seen = EnumSet.noneOf(MaterialForm.class);
        for (int i = 0; i < array.size(); i++) {
            String formPath = path + ".forms[" + i + "]";
            String key = expectString(array.get(i), formPath, errors);
            if (key == null) {
                continue;
            }
            var parsed = MaterialForm.byKey(key);
            if (parsed.isEmpty()) {
                errors.add(formPath + ": unknown material form '" + key + "' (allowed: " + MaterialForm.validKeysSummary() + ")");
                continue;
            }
            MaterialForm form = parsed.get();
            if (!seen.add(form)) {
                errors.add(formPath + ": duplicate form '" + form.key() + "'");
                continue;
            }
            if (materialId != null) {
                String regPath = form.registryPath(materialId);
                if (existingBuiltInPaths.contains(regPath)) {
                    errors.add(formPath + ": generated registry ID '" + ReSource.ID + ":" + regPath
                        + "' collides with a built-in ReSource ID; use 'selections' to configure existing built-in materials");
                } else if (!declaredPaths.add(regPath)) {
                    errors.add(formPath + ": generated registry ID '" + ReSource.ID + ":" + regPath
                        + "' collides with another declared custom material");
                }
            }
        }
        // EnumSet iteration preserves deterministic canonical MaterialForm ordinal order.
        return List.copyOf(seen);
    }

    private static MiningTier parseMiningTier(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("mining_tier")) {
            return MiningTier.IRON;
        }
        String raw = expectString(obj.get("mining_tier"), path + ".mining_tier", errors);
        if (raw == null) {
            return MiningTier.IRON;
        }
        MiningTier tier = MiningTier.byKey(raw.toLowerCase(Locale.ROOT));
        if (tier == null) {
            errors.add(path + ".mining_tier: unknown tier '" + raw + "' (allowed: none, stone, iron, diamond)");
            return MiningTier.IRON;
        }
        return tier;
    }

    private static int parseLightLevel(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("light_level")) {
            return 0;
        }
        JsonElement el = obj.get("light_level");
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            errors.add(path + ".light_level: must be an integer between 0 and 15");
            return 0;
        }
        double d = el.getAsDouble();
        int value = el.getAsInt();
        if (d != value || value < 0 || value > 15) {
            errors.add(path + ".light_level: must be an integer between 0 and 15, got " + el);
            return 0;
        }
        return value;
    }

    private static @Nullable Integer parseOptionalColor(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("color")) {
            return null;
        }
        String raw = expectString(obj.get("color"), path + ".color", errors);
        if (raw == null) {
            return null;
        }
        if (!HEX_COLOR_PATTERN.matcher(raw).matches()) {
            errors.add(path + ".color: must be a 6-digit hex RGB color like '#3B74D6', got '" + raw + "'");
            return null;
        }
        String hex = raw.startsWith("#") ? raw.substring(1) : raw;
        return Integer.parseInt(hex, 16);
    }

    private static RecipeOptions parseRecipeOptions(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("recipes")) {
            return RecipeOptions.ALL;
        }
        JsonElement el = obj.get("recipes");
        if (!el.isJsonObject()) {
            errors.add(path + ".recipes: must be a JSON object");
            return RecipeOptions.ALL;
        }
        JsonObject rec = el.getAsJsonObject();
        checkUnknownKeys(rec, path + ".recipes", RECIPE_KEYS, errors);
        return new RecipeOptions(
            parseOptionalBoolean(rec, "smelting", path + ".recipes", true, errors),
            parseOptionalBoolean(rec, "blasting", path + ".recipes", true, errors),
            parseOptionalBoolean(rec, "packing", path + ".recipes", true, errors),
            parseOptionalBoolean(rec, "unpacking", path + ".recipes", true, errors));
    }

    private static List<SelectionRule> parseSelections(JsonObject root, Defaults defaults, List<String> errors) {
        if (!root.has("selections")) {
            return List.of();
        }
        JsonElement element = root.get("selections");
        if (!element.isJsonArray()) {
            errors.add("$.selections: must be a JSON array");
            return List.of();
        }
        JsonArray array = element.getAsJsonArray();
        Map<String, SelectionRule> byKey = new TreeMap<>();

        for (int i = 0; i < array.size(); i++) {
            String path = "$.selections[" + i + "]";
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                errors.add(path + ": must be a JSON object");
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            checkUnknownKeys(obj, path, SELECTION_KEYS, errors);

            String material = requireString(obj, "material", path, errors);
            if (material != null && !MATERIAL_ID_PATTERN.matcher(material).matches()) {
                errors.add(path + ".material: must match [a-z][a-z0-9_]{0,47}, got '" + material + "'");
                material = null;
            }

            String formKey = requireString(obj, "form", path, errors);
            MaterialForm knownForm = null;
            if (formKey != null) {
                if (!MATERIAL_ID_PATTERN.matcher(formKey).matches()) {
                    errors.add(path + ".form: must match [a-z][a-z0-9_]{0,47}, got '" + formKey + "'");
                    formKey = null;
                } else {
                    knownForm = MaterialForm.byKey(formKey).orElse(null);
                }
            }

            Identifier tag = null;
            if (obj.has("tag")) {
                tag = parseIdentifier(obj.get("tag"), path + ".tag", errors);
            } else if (knownForm != null && material != null) {
                tag = knownForm.commonTagId(material);
            } else if (formKey != null) {
                errors.add(path + ".tag: required when form '" + formKey + "' is not a standard form ("
                    + MaterialForm.validKeysSummary() + ")");
            }

            List<SupplierSpec> preference = obj.has("supplier_preference")
                ? parseSupplierList(obj.get("supplier_preference"), path + ".supplier_preference", true, errors)
                : defaults.supplierPreference();
            if (preference.isEmpty()) {
                errors.add(path + ".supplier_preference: must contain at least one supplier namespace or item ID");
            }

            Map<String, Identifier> candidates = parseCandidates(obj, path, errors);
            Identifier fallback = obj.has("fallback")
                ? parseIdentifier(obj.get("fallback"), path + ".fallback", errors)
                : null;
            MissingProviderPolicy policy = parseMissingProviderPolicy(
                obj, "missing_provider", path, defaults.missingProvider(), errors);
            Set<GameplayUse> uses = obj.has("uses")
                ? parseUses(obj.get("uses"), path + ".uses", errors)
                : defaults.uses();
            Set<Identifier> extraItems = obj.has("extra_items")
                ? parseIdentifierSet(obj.get("extra_items"), path + ".extra_items", errors)
                : Set.of();
            Set<Identifier> excludeItems = obj.has("exclude_items")
                ? parseIdentifierSet(obj.get("exclude_items"), path + ".exclude_items", errors)
                : Set.of();
            Set<Identifier> excludeRecipes = obj.has("exclude_recipes")
                ? parseIdentifierSet(obj.get("exclude_recipes"), path + ".exclude_recipes", errors)
                : Set.of();
            Set<Identifier> allowedStackComponents = obj.has("allowed_stack_components")
                ? parseComponentIdSet(obj.get("allowed_stack_components"), path + ".allowed_stack_components", errors)
                : defaults.allowedStackComponents();
            Set<Identifier> ignoredPrototypeComponents = obj.has("ignored_prototype_components")
                ? parseComponentIdSet(obj.get("ignored_prototype_components"), path + ".ignored_prototype_components", errors)
                : defaults.ignoredPrototypeComponents();

            if (material != null && formKey != null && tag != null) {
                String ruleKey = material + "/" + formKey;
                if (byKey.containsKey(ruleKey)) {
                    errors.add(path + ": duplicate selection rule for '" + ruleKey + "'");
                } else {
                    byKey.put(ruleKey, new SelectionRule(
                        material, formKey, knownForm, tag, List.copyOf(preference), Map.copyOf(candidates),
                        fallback, policy, Set.copyOf(uses), Set.copyOf(extraItems), Set.copyOf(excludeItems),
                        Set.copyOf(excludeRecipes), Set.copyOf(allowedStackComponents),
                        Set.copyOf(ignoredPrototypeComponents)));
                }
            }
        }
        return List.copyOf(byKey.values());
    }

    private static List<RecipeAdapterDeclaration> parseRecipeAdapters(JsonObject root, List<String> errors) {
        if (!root.has("recipe_adapters")) {
            return List.of();
        }
        JsonElement element = root.get("recipe_adapters");
        if (!element.isJsonArray()) {
            errors.add("$.recipe_adapters: must be a JSON array");
            return List.of();
        }
        JsonArray array = element.getAsJsonArray();
        Map<String, RecipeAdapterDeclaration> byType = new TreeMap<>();
        for (int i = 0; i < array.size(); i++) {
            String path = "$.recipe_adapters[" + i + "]";
            JsonElement item = array.get(i);
            if (!item.isJsonObject()) {
                errors.add(path + ": must be a JSON object");
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            checkUnknownKeys(obj, path, RECIPE_ADAPTER_KEYS, errors);
            Identifier recipeType = obj.has("recipe_type")
                ? parseIdentifier(obj.get("recipe_type"), path + ".recipe_type", errors)
                : null;
            if (!obj.has("recipe_type")) {
                errors.add(path + ".recipe_type: required recipe type identifier missing");
            }
            List<String> resultPaths = obj.has("item_result_paths")
                ? parseAdapterPaths(obj.get("item_result_paths"), path + ".item_result_paths", errors)
                : List.of();
            List<String> ingredientPaths = obj.has("ingredient_paths")
                ? parseAdapterPaths(obj.get("ingredient_paths"), path + ".ingredient_paths", errors)
                : List.of();
            List<String> countedPaths = obj.has("counted_ingredient_paths")
                ? parseAdapterPaths(obj.get("counted_ingredient_paths"), path + ".counted_ingredient_paths", errors)
                : List.of();
            if (resultPaths.isEmpty() && ingredientPaths.isEmpty() && countedPaths.isEmpty()) {
                errors.add(path + ": must declare at least one non-empty path in 'item_result_paths', 'ingredient_paths', or 'counted_ingredient_paths'");
                continue;
            }
            if (recipeType != null) {
                String key = recipeType.toString();
                if (byType.containsKey(key)) {
                    errors.add(path + ".recipe_type: duplicate adapter declaration for '" + key + "'");
                } else {
                    byType.put(key, new RecipeAdapterDeclaration(recipeType, resultPaths, ingredientPaths, countedPaths));
                }
            }
        }
        return List.copyOf(byType.values());
    }

    /**
     * Parses a datapack recipe-adapter declaration file ({@code data/<ns>/resourceunified/recipe_adapters/*.json}).
     * Supports either a single adapter JSON object or a wrapper object with an {@code adapters} array.
     */
    public static List<RecipeAdapterDeclaration> parseDatapackRecipeAdapters(String jsonText, String sourceLabel,
                                                                             List<String> warnings) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(jsonText);
        } catch (JsonParseException ex) {
            warnings.add(sourceLabel + ": malformed JSON (" + ex.getMessage() + ")");
            return List.of();
        }
        if (!parsed.isJsonObject()) {
            warnings.add(sourceLabel + ": root value must be a JSON object");
            return List.of();
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonArray entries;
        if (root.has("adapters")) {
            if (!root.get("adapters").isJsonArray()) {
                warnings.add(sourceLabel + ".adapters: must be a JSON array");
                return List.of();
            }
            entries = root.getAsJsonArray("adapters");
        } else {
            entries = new JsonArray();
            entries.add(root);
        }
        JsonObject synthetic = new JsonObject();
        synthetic.add("recipe_adapters", entries);
        List<String> errors = new ArrayList<>();
        List<RecipeAdapterDeclaration> result = parseRecipeAdapters(synthetic, errors);
        for (String err : errors) {
            warnings.add(sourceLabel + ": " + err);
        }
        return result;
    }

    private static List<String> parseAdapterPaths(JsonElement element, String fieldPath, List<String> errors) {
        if (!element.isJsonArray()) {
            errors.add(fieldPath + ": must be a JSON array of JSON paths");
            return List.of();
        }
        JsonArray pathsArr = element.getAsJsonArray();
        Set<String> validPaths = new TreeSet<>();
        for (int j = 0; j < pathsArr.size(); j++) {
            String entryPath = fieldPath + "[" + j + "]";
            String p = expectString(pathsArr.get(j), entryPath, errors);
            if (p == null) {
                continue;
            }
            if (!RESULT_PATH_PATTERN.matcher(p).matches()) {
                errors.add(entryPath + ": invalid JSON path '" + p + "' (expected e.g. 'result', 'result.result', or 'results[]')");
            } else if (!validPaths.add(p)) {
                errors.add(entryPath + ": duplicate JSON path '" + p + "'");
            }
        }
        return List.copyOf(validPaths);
    }

    private static List<SupplierSpec> parseSupplierList(JsonElement element, String path, boolean requireNonEmpty,
                                                        List<String> errors) {
        if (!element.isJsonArray()) {
            errors.add(path + ": must be a JSON array of mod namespaces or item IDs");
            return List.of();
        }
        JsonArray array = element.getAsJsonArray();
        if (requireNonEmpty && array.isEmpty()) {
            errors.add(path + ": must contain at least one supplier entry");
            return List.of();
        }
        List<SupplierSpec> specs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < array.size(); i++) {
            String itemPath = path + "[" + i + "]";
            String raw = expectString(array.get(i), itemPath, errors);
            if (raw == null) {
                continue;
            }
            if (!seen.add(raw)) {
                errors.add(itemPath + ": duplicate supplier preference '" + raw + "'");
                continue;
            }
            if (raw.contains(":")) {
                Identifier id = Identifier.tryParse(raw);
                if (id == null) {
                    errors.add(itemPath + ": invalid item identifier '" + raw + "'");
                } else {
                    specs.add(new SupplierSpec(raw, id, null));
                }
            } else {
                if (!NAMESPACE_PATTERN.matcher(raw).matches()) {
                    errors.add(itemPath + ": invalid mod namespace '" + raw + "'");
                } else {
                    specs.add(new SupplierSpec(raw, null, raw));
                }
            }
        }
        return List.copyOf(specs);
    }

    private static Map<String, Identifier> parseCandidates(JsonObject obj, String path, List<String> errors) {
        if (!obj.has("candidates")) {
            return Map.of();
        }
        JsonElement el = obj.get("candidates");
        if (!el.isJsonObject()) {
            errors.add(path + ".candidates: must be a JSON object mapping mod namespace to item ID");
            return Map.of();
        }
        Map<String, Identifier> result = new TreeMap<>();
        for (var entry : el.getAsJsonObject().entrySet()) {
            String ns = entry.getKey();
            String entryPath = path + ".candidates." + ns;
            if (!NAMESPACE_PATTERN.matcher(ns).matches()) {
                errors.add(entryPath + ": invalid mod namespace key '" + ns + "'");
                continue;
            }
            Identifier itemId = parseIdentifier(entry.getValue(), entryPath, errors);
            if (itemId != null) {
                if (!itemId.getNamespace().equals(ns)) {
                    errors.add(entryPath + ": candidate item '" + itemId
                        + "' namespace does not match key '" + ns + "'");
                } else {
                    result.put(ns, itemId);
                }
            }
        }
        return result;
    }

    private static MissingProviderPolicy parseMissingProviderPolicy(JsonObject obj, String key, String parentPath,
                                                                    MissingProviderPolicy fallback, List<String> errors) {
        if (!obj.has(key)) {
            return fallback;
        }
        String raw = expectString(obj.get(key), parentPath + "." + key, errors);
        if (raw == null) {
            return fallback;
        }
        MissingProviderPolicy policy = MissingProviderPolicy.byKey(raw.toLowerCase(Locale.ROOT));
        if (policy == null) {
            errors.add(parentPath + "." + key + ": unknown policy '" + raw
                + "' (allowed: fallback, warn, keep_original, fail)");
            return fallback;
        }
        return policy;
    }

    private static Set<GameplayUse> parseUses(JsonElement element, String path, List<String> errors) {
        if (!element.isJsonArray()) {
            errors.add(path + ": must be a JSON array (subset of: recipes, loot, pickup, inventory)");
            return Set.of();
        }
        EnumSet<GameplayUse> uses = EnumSet.noneOf(GameplayUse.class);
        JsonArray array = element.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            String itemPath = path + "[" + i + "]";
            String raw = expectString(array.get(i), itemPath, errors);
            if (raw == null) {
                continue;
            }
            GameplayUse use = GameplayUse.byKey(raw.toLowerCase(Locale.ROOT));
            if (use == null) {
                errors.add(itemPath + ": unknown gameplay use '" + raw + "' (allowed: recipes, loot, pickup, inventory)");
            } else if (!uses.add(use)) {
                errors.add(itemPath + ": duplicate gameplay use '" + use.key() + "'");
            }
        }
        return Set.copyOf(uses);
    }

    private static Set<Identifier> parseComponentIdSet(JsonElement element, String path, List<String> errors) {
        if (!element.isJsonArray()) {
            errors.add(path + ": must be a JSON array of component identifiers");
            return Set.of();
        }
        Set<Identifier> ids = new TreeSet<>(Comparator.comparing(Identifier::toString));
        JsonArray array = element.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            String itemPath = path + "[" + i + "]";
            Identifier id = parseIdentifier(array.get(i), itemPath, errors);
            if (id == null) {
                continue;
            }
            if (MAX_STACK_SIZE_COMPONENT.equals(id)) {
                errors.add(itemPath + ": '" + MAX_STACK_SIZE_COMPONENT
                    + "' cannot be overridden because converting across different stack limits can create invalid or truncated stacks");
                continue;
            }
            ids.add(id);
        }
        return ids;
    }

    private static Set<Identifier> parseIdentifierSet(JsonElement element, String path, List<String> errors) {
        if (!element.isJsonArray()) {
            errors.add(path + ": must be a JSON array of resource identifiers");
            return Set.of();
        }
        Set<Identifier> ids = new TreeSet<>(Comparator.comparing(Identifier::toString));
        JsonArray array = element.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            Identifier id = parseIdentifier(array.get(i), path + "[" + i + "]", errors);
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static @Nullable Identifier parseIdentifier(JsonElement element, String path, List<String> errors) {
        String raw = expectString(element, path, errors);
        if (raw == null) {
            return null;
        }
        if (!raw.contains(":")) {
            errors.add(path + ": resource identifier must include an explicit namespace (e.g. 'modid:name'), got '" + raw + "'");
            return null;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            errors.add(path + ": invalid resource identifier '" + raw + "'");
            return null;
        }
        return id;
    }

    private static boolean parseOptionalBoolean(JsonObject obj, String key, String parentPath, boolean fallback,
                                                List<String> errors) {
        if (!obj.has(key)) {
            return fallback;
        }
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            errors.add(parentPath + "." + key + ": must be a boolean");
            return fallback;
        }
        return el.getAsBoolean();
    }

    private static @Nullable String requireString(JsonObject obj, String key, String parentPath, List<String> errors) {
        if (!obj.has(key)) {
            errors.add(parentPath + "." + key + ": required string field missing");
            return null;
        }
        return expectString(obj.get(key), parentPath + "." + key, errors);
    }

    private static @Nullable String expectString(JsonElement element, String path, List<String> errors) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            errors.add(path + ": must be a string");
            return null;
        }
        return element.getAsString();
    }

    private static void checkUnknownKeys(JsonObject obj, String path, Set<String> allowed, List<String> errors) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                errors.add(path + "." + key + ": unknown field (allowed: "
                    + allowed.stream().sorted().collect(Collectors.joining(", ")) + ")");
            }
        }
    }

    private static String defaultDisplayName(String id) {
        String[] parts = id.split("_");
        var out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.toString();
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Returns an updated in-memory copy reflecting UI-edited toggles while preserving the startup
     * profile identity and custom material declarations.
     */
    public PackConfig withUiOptions(UnificationMode unificationMode, boolean unifySingleProviderOres,
                                    boolean deduplicateRecipes, EmiOptions emi) {
        Defaults updatedDefaults = new Defaults(
            defaults.supplierPreference(), defaults.missingProvider(), defaults.uses(),
            defaults.allowedStackComponents(), defaults.ignoredPrototypeComponents(), deduplicateRecipes);
        boolean stillDefault = defaultProfile
            && unificationMode == DEFAULT.unificationMode
            && unifySingleProviderOres == DEFAULT.unifySingleProviderOres
            && deduplicateRecipes == DEFAULT.defaults.deduplicateRecipes();
        return new PackConfig(
            stillDefault, schemaVersion, profileId, requireClientConfigMatch, sourceLabel,
            unificationMode, unifySingleProviderOres, protectedMods, protectedRecipes, emi,
            updatedDefaults, materials, selections, recipeAdapters);
    }

    /**
     * Merges only client-side viewer/EMI options into {@code config/resourceunified/pack.json}
     * without touching server-authoritative fields or changing {@link IdentitySnapshot#configFingerprint()}.
     */
    public static void saveEmiOptions(Path configPath, EmiOptions emi) throws IOException {
        JsonObject root = loadOrInitUiRoot(configPath);
        writeEmiSection(root, emi);
        writeJsonAtomic(configPath, root);
    }

    /**
     * Merges user-toggled options into {@code config/resourceunified/pack.json} without clobbering
     * existing {@code materials}, {@code selections}, {@code protected_mods}, {@code protected_recipes},
     * or {@code recipe_adapters}.
     */
    public static void saveUiOptions(Path configPath, UnificationMode unificationMode, boolean unifySingleProviderOres,
                                     boolean deduplicateRecipes, EmiOptions emi) throws IOException {
        JsonObject root = loadOrInitUiRoot(configPath);
        root.addProperty("unification_mode", unificationMode.key());
        root.addProperty("unify_single_provider_ores", unifySingleProviderOres);

        JsonObject defaultsObj = root.has("defaults") && root.get("defaults").isJsonObject()
            ? root.getAsJsonObject("defaults")
            : new JsonObject();
        defaultsObj.addProperty("deduplicate_recipes", deduplicateRecipes);
        root.add("defaults", defaultsObj);

        writeEmiSection(root, emi);
        writeJsonAtomic(configPath, root);
    }

    private static JsonObject loadOrInitUiRoot(Path configPath) throws IOException {
        JsonObject root;
        if (Files.exists(configPath)) {
            JsonElement parsed = JsonParser.parseString(Files.readString(configPath, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IOException("Existing " + configPath + " is not a JSON object");
            }
            root = parsed.getAsJsonObject();
        } else {
            root = new JsonObject();
            root.addProperty("schema_version", SCHEMA_VERSION);
            root.addProperty("profile_id", "default");
            root.addProperty("require_client_config_match", false);
        }
        if (!root.has("schema_version")) {
            root.addProperty("schema_version", SCHEMA_VERSION);
        }
        return root;
    }

    private static void writeEmiSection(JsonObject root, EmiOptions emi) {
        JsonObject emiObj = root.has("emi") && root.get("emi").isJsonObject()
            ? root.getAsJsonObject("emi")
            : new JsonObject();
        emiObj.addProperty("hide_replaced_items", emi.hideReplacedItems());
        emiObj.addProperty("canonicalize_slots", emi.canonicalizeSlots());
        emiObj.addProperty("search_aliases", emi.searchAliases());
        emiObj.addProperty("worldgen_pages", emi.worldgenPages());
        root.add("emi", emiObj);
    }

    private static void writeJsonAtomic(Path configPath, JsonObject root) throws IOException {
        Path parent = configPath.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent != null ? parent : Path.of("."), ".pack-", ".tmp");
        try {
            Files.writeString(tmp, PRETTY_GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, configPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static void writeDiagnostics(@Nullable Path diagnosticsPath, String source, List<String> errors) {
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
            payload.put("status", "invalid_configuration");
            payload.put("source", source);
            payload.put("error_count", errors.size());
            payload.put("errors", errors);
            Files.writeString(diagnosticsPath, PRETTY_GSON.toJson(payload) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOGGER.warn("Unable to write ReSource pack diagnostics to {}", diagnosticsPath, ex);
        }
    }
}
