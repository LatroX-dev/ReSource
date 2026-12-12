package dev.latrox.resourceunified.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Discovers recipe IDs explicitly referenced by advancements, questbooks and in-game
 * guidebooks so recipe deduplication preserves their targets.
 *
 * <p>Covers standard modpack formats (Embers Questing, FTB Quests, Patchouli, Modonomicon,
 * GuideME / AE2 Guide) across active datapacks, mod JAR guidebook assets, and instance config /
 * resource directories. Auto-generated vanilla recipe-book unlock advancements are intentionally
 * excluded so duplicate crafting and smelting recipes still deduplicate cleanly.
 */
public final class RecipeReferenceScanner {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long MAX_FILE_BYTES = 2L * 1024L * 1024L;

    /** Matches JSON keys such as recipe, recipe2, recipes, recipe_id, recipe_id_1, recipeId. */
    private static final Pattern RECIPE_KEY_PATTERN =
        Pattern.compile("(?i)^recipes?(?:_?id)?(?:_?[1-9]\\d*|s)?$");

    /** Lenient fallback for JSON files containing comments or trailing commas. */
    private static final Pattern JSON_RECIPE_FALLBACK_PATTERN = Pattern.compile(
        "\"(?i:recipes?(?:_?id)?(?:_?[1-9]\\d*|s)?)\"\\s*:\\s*(?:\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"|\\[([^\\]]*)\\])");

    /** FTB Quests SNBT fields: {@code recipe: "mod:id"} and {@code recipes: ["mod:a", "mod:b"]}. */
    private static final Pattern SNBT_RECIPE_PATTERN = Pattern.compile(
        "\\b(?i:recipes?(?:_?id)?(?:_?[1-9]\\d*|s)?)\\s*:\\s*(?:\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"|\\[([^\\]]*)\\])");

    /** GuideME / AE2 Guide markdown embeds: {@code <Recipe id="mod:recipe_id" />}. */
    private static final Pattern MARKDOWN_RECIPE_PATTERN = Pattern.compile(
        "<Recipe\\b[^>]*\\bid\\s*=\\s*\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"",
        Pattern.CASE_INSENSITIVE);

    private static final Pattern QUOTED_ID_PATTERN = Pattern.compile("\"([a-z0-9_.-]+:[a-z0-9_./-]+)\"");

    private static volatile Set<Identifier> referencedRecipes = Set.of();
    private static volatile @Nullable Set<Identifier> cachedModJarAssetReferences;

    private RecipeReferenceScanner() {}

    public static Set<Identifier> referencedRecipes() {
        return referencedRecipes;
    }

    /** Refreshes referenced recipe IDs during server startup and {@code /reload}. */
    public static void refresh(@Nullable ResourceManager resourceManager, @Nullable Path gameDir) {
        Set<Identifier> found = new HashSet<>();
        if (resourceManager != null) {
            scanResourceManager(resourceManager, "advancement", found);
            scanResourceManager(resourceManager, "modonomicon", found);
            scanResourceManager(resourceManager, "patchouli_books", found);
            scanResourceManager(resourceManager, "guides", found);
        }
        found.addAll(modJarAssetReferences());
        if (gameDir != null) {
            scanDirectory(gameDir.resolve("config/embersquesting"), false, found);
            scanDirectory(gameDir.resolve("config/ftbquests"), false, found);
            scanDirectory(gameDir.resolve("patchouli_books"), false, found);
            scanDirectory(gameDir.resolve("config/paxi/resourcepacks"), true, found);
            scanDirectory(gameDir.resolve("openloader/resources"), true, found);
            scanDirectory(gameDir.resolve("kubejs/assets"), true, found);
        }
        referencedRecipes = Set.copyOf(found);
        if (!found.isEmpty()) {
            LOGGER.info("ReSource detected {} advancement/quest/guidebook recipe reference(s) protected during deduplication",
                found.size());
        }
    }

    private static void scanResourceManager(ResourceManager resourceManager, String rootDir, Set<Identifier> out) {
        var resources = resourceManager.listResources(rootDir, id -> {
            String p = id.getPath().toLowerCase(Locale.ROOT);
            return p.endsWith(".json") || p.endsWith(".md");
        });
        for (var entry : resources.entrySet()) {
            String path = entry.getKey().getPath().toLowerCase(Locale.ROOT);
            try (var reader = entry.getValue().openAsReader()) {
                String text = readAll(reader);
                if ("advancement".equals(rootDir)) {
                    extractAdvancementCriteria(text, out);
                } else if (path.endsWith(".json")) {
                    extractFromJson(text, out);
                } else if (path.endsWith(".md")) {
                    extractFromMarkdown(text, out);
                }
            } catch (Exception ignored) {
                // Minecraft reports malformed advancement data during its own reload.
            }
        }
    }

    /** A recipe book unlock rewards a recipe. A crafted criterion checks its exact ID. */
    static void extractAdvancementCriteria(String text, Set<Identifier> out) {
        if (!text.contains("recipe_crafted") && !text.contains("recipe_unlocked")) return;
        if (!(JsonParser.parseString(text) instanceof JsonObject advancement)
                || !(advancement.get("criteria") instanceof JsonObject criteria)) return;
        boolean bookUnlock = advancement.get("parent") instanceof JsonPrimitive parent
            && parent.getAsString().equals("minecraft:recipes/root") && !advancement.has("display");
        for (var value : criteria.asMap().values()) {
            if (!(value instanceof JsonObject criterion)
                    || !(criterion.get("trigger") instanceof JsonPrimitive trigger)
                    || !(criterion.get("conditions") instanceof JsonObject conditions)) continue;
            var raw = switch (trigger.getAsString()) {
                case "minecraft:recipe_crafted", "minecraft:crafter_recipe_crafted",
                     "recipe_crafted", "crafter_recipe_crafted" -> conditions.get("recipe_id");
                case "minecraft:recipe_unlocked", "recipe_unlocked" -> bookUnlock ? null : conditions.get("recipe");
                default -> null;
            };
            if (raw instanceof JsonPrimitive name && name.isString()) {
                var id = Identifier.tryParse(name.getAsString());
                if (id != null) out.add(id);
            }
        }
    }

    private static Set<Identifier> modJarAssetReferences() {
        Set<Identifier> cached = cachedModJarAssetReferences;
        if (cached != null) {
            return cached;
        }
        ModList modList = ModList.get();
        if (modList == null) {
            return Set.of();
        }
        Set<Identifier> found = new HashSet<>();
        for (IModFileInfo modFileInfo : modList.getModFiles()) {
            try {
                modFileInfo.getFile().getContents().visitContent("assets", (relativePath, resource) -> {
                    if (!isGuidebookAssetPath(relativePath)) {
                        return;
                    }
                    String low = relativePath.toLowerCase(Locale.ROOT);
                    try (var reader = resource.bufferedReader(StandardCharsets.UTF_8)) {
                        String text = readAll(reader);
                        if (low.endsWith(".json")) {
                            extractFromJson(text, found);
                        } else if (low.endsWith(".md")) {
                            extractFromMarkdown(text, found);
                        }
                    } catch (Exception ignored) {
                        // Ignore unreadable mod book resources.
                    }
                });
            } catch (Exception ignored) {
                // Ignore mod files without scannable assets.
            }
        }
        Set<Identifier> snapshot = Set.copyOf(found);
        cachedModJarAssetReferences = snapshot;
        return snapshot;
    }

    static void scanDirectory(Path root, boolean requireGuidePathSegment, Set<Identifier> out) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root, 12)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                String normalized = root.relativize(file).toString().replace('\\', '/');
                String low = normalized.toLowerCase(Locale.ROOT);
                if (low.endsWith(".zip") && requireGuidePathSegment) {
                    scanZipArchive(file, out);
                    return;
                }
                if (requireGuidePathSegment && !isGuidebookAssetPath("/" + normalized)) {
                    return;
                }
                if (!low.endsWith(".json") && !low.endsWith(".snbt") && !low.endsWith(".md")) {
                    return;
                }
                try {
                    if (Files.size(file) > MAX_FILE_BYTES) {
                        return;
                    }
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    if (low.endsWith(".json")) {
                        extractFromJson(text, out);
                    } else if (low.endsWith(".snbt")) {
                        extractFromSnbt(text, out);
                    } else if (low.endsWith(".md")) {
                        extractFromMarkdown(text, out);
                    }
                } catch (Exception ignored) {
                    // Ignore unreadable external config/guide files.
                }
            });
        } catch (IOException | RuntimeException ignored) {
            // Ignore unreadable directories or broken symlinks.
        }
    }

    private static void scanZipArchive(Path zipPath, Set<Identifier> out) {
        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || entry.getSize() > MAX_FILE_BYTES) {
                    continue;
                }
                String name = entry.getName();
                if (!isGuidebookAssetPath("/" + name)) {
                    continue;
                }
                String low = name.toLowerCase(Locale.ROOT);
                try (var in = zip.getInputStream(entry)) {
                    String text = readBounded(in);
                    if (text == null) {
                        continue;
                    }
                    if (low.endsWith(".json")) {
                        extractFromJson(text, out);
                    } else if (low.endsWith(".md")) {
                        extractFromMarkdown(text, out);
                    }
                } catch (Exception ignored) {
                    // Ignore unreadable zip entries.
                }
            }
        } catch (Exception ignored) {
            // Ignore unreadable zip archives.
        }
    }

    private static @Nullable String readBounded(InputStream in) throws IOException {
        byte[] data = in.readNBytes((int) MAX_FILE_BYTES + 1);
        if (data.length > MAX_FILE_BYTES) {
            return null;
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    static boolean isGuidebookAssetPath(String relativePath) {
        int len = relativePath.length();
        boolean isJson = len > 5 && relativePath.regionMatches(true, len - 5, ".json", 0, 5);
        boolean isMd = !isJson && len > 3 && relativePath.regionMatches(true, len - 3, ".md", 0, 3);
        if (!isJson && !isMd) {
            return false;
        }
        String normalized = "/" + relativePath.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.contains("/patchouli_books/")
            || normalized.contains("/modonomicon/")
            || normalized.contains("/ae2guide/")
            || normalized.contains("/guides/")
            || normalized.contains("/guidebook/");
    }

    static void extractFromJson(String text, Set<Identifier> out) {
        if (!text.contains(":")) {
            return;
        }
        try {
            JsonElement parsed = JsonParser.parseString(text);
            walkJson(parsed, out);
        } catch (JsonParseException ex) {
            extractByPattern(JSON_RECIPE_FALLBACK_PATTERN, text, out);
        }
    }

    private static void walkJson(@Nullable JsonElement element, Set<Identifier> out) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            for (var entry : obj.entrySet()) {
                String key = entry.getKey();
                JsonElement val = entry.getValue();
                if (RECIPE_KEY_PATTERN.matcher(key).matches()) {
                    collectRecipeValue(val, out);
                } else {
                    walkJson(val, out);
                }
            }
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                walkJson(child, out);
            }
        }
    }

    private static void collectRecipeValue(@Nullable JsonElement value, Set<Identifier> out) {
        if (value == null || value.isJsonNull()) {
            return;
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            addIdentifier(value.getAsString(), out);
            return;
        }
        if (value.isJsonArray()) {
            JsonArray arr = value.getAsJsonArray();
            for (JsonElement el : arr) {
                collectRecipeValue(el, out);
            }
            return;
        }
        if (value.isJsonObject()) {
            JsonObject obj = value.getAsJsonObject();
            for (String field : java.util.List.of("id", "recipe", "recipe_id")) {
                JsonElement direct = obj.get(field);
                if (direct != null && direct.isJsonPrimitive() && direct.getAsJsonPrimitive().isString()) {
                    addIdentifier(direct.getAsString(), out);
                }
            }
            walkJson(value, out);
        }
    }

    static void extractFromSnbt(String text, Set<Identifier> out) {
        if (!text.contains(":")) {
            return;
        }
        extractByPattern(SNBT_RECIPE_PATTERN, text, out);
    }

    static void extractFromMarkdown(String text, Set<Identifier> out) {
        if (!text.contains(":")) {
            return;
        }
        Matcher matcher = MARKDOWN_RECIPE_PATTERN.matcher(text);
        while (matcher.find()) {
            addIdentifier(matcher.group(1), out);
        }
    }

    private static void extractByPattern(Pattern pattern, String text, Set<Identifier> out) {
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String single = matcher.group(1);
            if (single != null) {
                addIdentifier(single, out);
            }
            String list = matcher.group(2);
            if (list != null) {
                Matcher item = QUOTED_ID_PATTERN.matcher(list);
                while (item.find()) {
                    addIdentifier(item.group(1), out);
                }
            }
        }
    }

    private static void addIdentifier(String raw, Set<Identifier> out) {
        if (!raw.contains(":")) {
            return;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id != null) {
            out.add(id);
        }
    }

    private static String readAll(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        int read;
        while ((read = reader.read(buf)) >= 0) {
            sb.append(buf, 0, read);
            if (sb.length() > MAX_FILE_BYTES) {
                break;
            }
        }
        return sb.toString();
    }
}
