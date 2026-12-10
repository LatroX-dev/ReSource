package dev.latrox.resourceunified.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.latrox.resourceunified.ReSource;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.AbstractPackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.pack.PackFormat;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import org.jspecify.annotations.Nullable;

/**
 * Generates deterministic in-memory server data (tags, mining tiers, loot tables, baseline
 * recipes, global loot modifier wiring) and client assets (English names, blockstates,
 * fallback models, optional tinting) for pack-declared custom materials.
 *
 * <p>Mounted at {@link Pack.Position#BOTTOM} so any world datapack or resource pack overrides
 * generated entries cleanly. Completely inactive on the default profile.
 */
public final class PackVirtualResources {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private PackVirtualResources() {}

    public static void onAddPackFinders(AddPackFindersEvent event, PackConfig config) {
        if (event.getPackType() == PackType.SERVER_DATA) {
            if (!config.hasCustomMaterials()) {
                return;
            }
            Map<Identifier, byte[]> dataFiles = buildServerData(config);
            registerVirtualPack(event, PackType.SERVER_DATA,
                ReSource.ID + ":pack_generated_data",
                "ReSource Pack-Defined Material Data",
                dataFiles);
        } else if (event.getPackType() == PackType.CLIENT_RESOURCES) {
            if (!config.hasCustomMaterials()) {
                return;
            }
            Map<Identifier, byte[]> assetFiles = buildClientAssets(config);
            registerVirtualPack(event, PackType.CLIENT_RESOURCES,
                ReSource.ID + ":pack_generated_assets",
                "ReSource Pack-Defined Material Assets",
                assetFiles);
        }
    }

    private static void registerVirtualPack(AddPackFindersEvent event, PackType type, String id,
                                            String title, Map<Identifier, byte[]> files) {
        byte[] mcmeta = buildPackMcmeta(type, title);
        PackLocationInfo info = new PackLocationInfo(id, Component.literal(title), PackSource.BUILT_IN, Optional.empty());
        Pack.ResourcesSupplier supplier = new Pack.ResourcesSupplier() {
            @Override
            public PackResources openPrimary(PackLocationInfo location) {
                return new MemoryPackResources(location, type, mcmeta, files);
            }

            @Override
            public PackResources openFull(PackLocationInfo location, Pack.Metadata metadata) {
                return new MemoryPackResources(location, type, mcmeta, files);
            }
        };
        PackSelectionConfig selection = new PackSelectionConfig(true, Pack.Position.BOTTOM, false);
        event.addRepositorySource(consumer -> {
            Pack pack = Pack.readMetaAndCreate(info, supplier, type, selection);
            if (pack != null) {
                consumer.accept(pack);
            }
        });
    }

    private static byte[] buildPackMcmeta(PackType type, String description) {
        PackFormat format = SharedConstants.getCurrentVersion().packVersion(type);
        JsonObject pack = new JsonObject();
        pack.addProperty("description", description);
        JsonArray ver = new JsonArray();
        ver.add(format.major());
        ver.add(format.minor());
        pack.add("min_format", ver);
        pack.add("max_format", ver.deepCopy());
        JsonObject root = new JsonObject();
        root.add("pack", pack);
        return jsonBytes(root);
    }

    static Map<Identifier, byte[]> buildServerData(PackConfig config) {
        Map<Identifier, byte[]> files = new TreeMap<>(Comparator.comparing(Identifier::toString));
        Map<Identifier, Set<String>> blockTags = new TreeMap<>(Comparator.comparing(Identifier::toString));
        Map<Identifier, Set<String>> itemTags = new TreeMap<>(Comparator.comparing(Identifier::toString));

        for (PackConfig.MaterialDeclaration material : config.materials()) {
            String matId = material.id();
            Identifier oreDrop = resolveOreDropId(material);

            for (MaterialForm form : material.forms()) {
                Identifier entryId = form.defaultId(matId);
                String entryStr = entryId.toString();

                // Item common tag + parent category tag.
                addTagValue(itemTags, form.commonTagId(matId), entryStr);
                addTagValue(itemTags, form.commonCategoryTagId(), "#" + form.commonTagId(matId));

                if (form.isBlock()) {
                    addTagValue(blockTags, form.commonTagId(matId), entryStr);
                    addTagValue(blockTags, form.commonCategoryTagId(), "#" + form.commonTagId(matId));
                    addTagValue(blockTags, Identifier.fromNamespaceAndPath("minecraft", "mineable/pickaxe"), entryStr);
                    if (material.miningTier().blockTagPath() != null) {
                        addTagValue(blockTags, Identifier.fromNamespaceAndPath("minecraft",
                            material.miningTier().blockTagPath()), entryStr);
                    }
                    if (form.isOre()) {
                        addTagValue(blockTags, Identifier.fromNamespaceAndPath("c", "ores_in_ground/" + form.hostTagSuffix()), entryStr);
                        addTagValue(blockTags, Identifier.fromNamespaceAndPath("c", "ore_rates/singular"), entryStr);
                        addTagValue(itemTags, Identifier.fromNamespaceAndPath("c", "ores_in_ground/" + form.hostTagSuffix()), entryStr);
                        addTagValue(itemTags, Identifier.fromNamespaceAndPath("c", "ore_rates/singular"), entryStr);
                        Identifier dropTarget = oreDrop != null ? oreDrop : entryId;
                        files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "loot_table/blocks/" + entryId.getPath() + ".json"),
                            jsonBytes(buildOreLootTable(entryId, dropTarget)));
                    } else if (form.isStorageBlock()) {
                        files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "loot_table/blocks/" + entryId.getPath() + ".json"),
                            jsonBytes(buildDropSelfLootTable(entryId)));
                    }
                }
            }

            addBaselineRecipes(material, files);
        }

        for (var entry : blockTags.entrySet()) {
            Identifier path = Identifier.fromNamespaceAndPath(
                entry.getKey().getNamespace(), "tags/block/" + entry.getKey().getPath() + ".json");
            files.put(path, jsonBytes(buildTagJson(entry.getValue())));
        }
        for (var entry : itemTags.entrySet()) {
            Identifier path = Identifier.fromNamespaceAndPath(
                entry.getKey().getNamespace(), "tags/item/" + entry.getKey().getPath() + ".json");
            files.put(path, jsonBytes(buildTagJson(entry.getValue())));
        }

        return files;
    }

    private static @Nullable Identifier resolveOreDropId(PackConfig.MaterialDeclaration material) {
        if (material.hasForm(MaterialForm.RAW)) {
            return MaterialForm.RAW.defaultId(material.id());
        }
        if (material.hasForm(MaterialForm.GEM)) {
            return MaterialForm.GEM.defaultId(material.id());
        }
        return null;
    }

    private static void addBaselineRecipes(PackConfig.MaterialDeclaration material, Map<Identifier, byte[]> files) {
        String id = material.id();
        PackConfig.RecipeOptions opts = material.recipes();
        MaterialForm smeltTargetForm = material.hasForm(MaterialForm.INGOT) ? MaterialForm.INGOT
            : (material.hasForm(MaterialForm.GEM) ? MaterialForm.GEM : null);

        if (smeltTargetForm != null) {
            Identifier target = smeltTargetForm.defaultId(id);
            for (MaterialForm oreForm : List.of(MaterialForm.ORE, MaterialForm.DEEPSLATE_ORE,
                    MaterialForm.NETHER_ORE, MaterialForm.END_ORE)) {
                if (material.hasForm(oreForm)) {
                    addCooking(files, oreForm.defaultId(id), target, 0.7F, 0.7F, opts);
                }
            }
            if (material.hasForm(MaterialForm.RAW)) {
                addCooking(files, MaterialForm.RAW.defaultId(id), target, 0.7F, 0.7F, opts);
            }
            if (material.hasForm(MaterialForm.DUST)) {
                addCooking(files, MaterialForm.DUST.defaultId(id), target, 0.3F, 0.3F, opts);
            }
        }
        if (material.hasForm(MaterialForm.RAW_BLOCK) && material.hasForm(MaterialForm.BLOCK)) {
            addCooking(files, MaterialForm.RAW_BLOCK.defaultId(id), MaterialForm.BLOCK.defaultId(id), 0.7F, 0.7F, opts);
        }
        if (material.hasForm(MaterialForm.RAW) && material.hasForm(MaterialForm.RAW_BLOCK)) {
            addStoragePair(files, MaterialForm.RAW.defaultId(id), MaterialForm.RAW_BLOCK.defaultId(id), opts);
        }
        if (material.hasForm(MaterialForm.INGOT) && material.hasForm(MaterialForm.BLOCK)) {
            addStoragePair(files, MaterialForm.INGOT.defaultId(id), MaterialForm.BLOCK.defaultId(id), opts);
        } else if (material.hasForm(MaterialForm.GEM) && material.hasForm(MaterialForm.BLOCK)) {
            addStoragePair(files, MaterialForm.GEM.defaultId(id), MaterialForm.BLOCK.defaultId(id), opts);
        }
        if (material.hasForm(MaterialForm.NUGGET) && material.hasForm(MaterialForm.INGOT)) {
            addStoragePair(files, MaterialForm.NUGGET.defaultId(id), MaterialForm.INGOT.defaultId(id), opts);
        }
    }

    private static void addCooking(Map<Identifier, byte[]> files, Identifier input, Identifier output,
                                   float smeltingXp, float blastingXp, PackConfig.RecipeOptions opts) {
        if (opts.smelting()) {
            files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "recipe/custom/smelting/" + input.getPath() + ".json"),
                jsonBytes(buildCookingJson("minecraft:smelting", input, output, smeltingXp, 200)));
        }
        if (opts.blasting()) {
            files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "recipe/custom/blasting/" + input.getPath() + ".json"),
                jsonBytes(buildCookingJson("minecraft:blasting", input, output, blastingXp, 100)));
        }
    }

    private static void addStoragePair(Map<Identifier, byte[]> files, Identifier unpacked, Identifier packed,
                                       PackConfig.RecipeOptions opts) {
        if (opts.packing()) {
            files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "recipe/custom/packing/" + unpacked.getPath() + ".json"),
                jsonBytes(buildPackingJson(unpacked, packed)));
        }
        if (opts.unpacking()) {
            files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "recipe/custom/unpacking/" + packed.getPath() + ".json"),
                jsonBytes(buildUnpackingJson(packed, unpacked)));
        }
    }

    static Map<Identifier, byte[]> buildClientAssets(PackConfig config) {
        Map<Identifier, byte[]> files = new TreeMap<>(Comparator.comparing(Identifier::toString));
        JsonObject lang = new JsonObject();

        for (PackConfig.MaterialDeclaration material : config.materials()) {
            for (MaterialForm form : material.forms()) {
                String path = form.registryPath(material.id());
                String displayName = form.displayName(material.displayName());
                if (form.isBlock()) {
                    lang.addProperty("block." + ReSource.ID + "." + path, displayName);
                    files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "blockstates/" + path + ".json"),
                        jsonBytes(buildSimpleBlockstate(path)));
                    JsonObject blockModel = form.isOre()
                        ? buildOreBlockModel(form)
                        : buildStorageBlockModel(form == MaterialForm.RAW_BLOCK);
                    files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "models/block/" + path + ".json"),
                        jsonBytes(blockModel));
                    files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "items/" + path + ".json"),
                        jsonBytes(buildItemModelDef(ReSource.ID + ":block/" + path, null)));
                } else {
                    lang.addProperty("item." + ReSource.ID + "." + path, displayName);
                    files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "models/item/" + path + ".json"),
                        jsonBytes(buildFlatItemModel(form.fallbackItemTexture())));
                    files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "items/" + path + ".json"),
                        jsonBytes(buildItemModelDef(ReSource.ID + ":item/" + path, material.colorRgb())));
                }
            }
        }
        files.put(Identifier.fromNamespaceAndPath(ReSource.ID, "lang/en_us.json"), jsonBytes(lang));
        return files;
    }

    private static void addTagValue(Map<Identifier, Set<String>> tags, Identifier tagId, String value) {
        tags.computeIfAbsent(tagId, ignored -> new TreeSet<>()).add(value);
    }

    private static JsonObject buildTagJson(Set<String> values) {
        JsonObject obj = new JsonObject();
        obj.addProperty("replace", false);
        JsonArray arr = new JsonArray();
        for (String v : values) {
            arr.add(v);
        }
        obj.add("values", arr);
        return obj;
    }

    private static JsonObject buildOreLootTable(Identifier blockId, Identifier dropId) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "minecraft:block");
        JsonArray pools = new JsonArray();
        JsonObject pool = new JsonObject();
        pool.addProperty("bonus_rolls", 0.0);
        pool.addProperty("rolls", 1.0);

        JsonArray entries = new JsonArray();
        JsonObject alt = new JsonObject();
        alt.addProperty("type", "minecraft:alternatives");
        JsonArray children = new JsonArray();

        // Silk Touch branch.
        JsonObject silkEntry = new JsonObject();
        silkEntry.addProperty("type", "minecraft:item");
        silkEntry.addProperty("name", blockId.toString());
        JsonArray silkConds = new JsonArray();
        JsonObject matchTool = new JsonObject();
        matchTool.addProperty("condition", "minecraft:match_tool");
        JsonObject predicate = new JsonObject();
        JsonObject predicates = new JsonObject();
        JsonArray enchList = new JsonArray();
        JsonObject silkEnch = new JsonObject();
        silkEnch.addProperty("enchantments", "minecraft:silk_touch");
        JsonObject levels = new JsonObject();
        levels.addProperty("min", 1);
        silkEnch.add("levels", levels);
        enchList.add(silkEnch);
        predicates.add("minecraft:enchantments", enchList);
        predicate.add("predicates", predicates);
        matchTool.add("predicate", predicate);
        silkConds.add(matchTool);
        silkEntry.add("conditions", silkConds);
        children.add(silkEntry);

        // Normal / Fortune branch.
        JsonObject normalEntry = new JsonObject();
        normalEntry.addProperty("type", "minecraft:item");
        normalEntry.addProperty("name", dropId.toString());
        JsonArray functions = new JsonArray();
        if (!dropId.equals(blockId)) {
            JsonObject fortune = new JsonObject();
            fortune.addProperty("function", "minecraft:apply_bonus");
            fortune.addProperty("enchantment", "minecraft:fortune");
            fortune.addProperty("formula", "minecraft:ore_drops");
            functions.add(fortune);
        }
        JsonObject decay = new JsonObject();
        decay.addProperty("function", "minecraft:explosion_decay");
        functions.add(decay);
        normalEntry.add("functions", functions);
        children.add(normalEntry);

        alt.add("children", children);
        entries.add(alt);
        pool.add("entries", entries);
        pools.add(pool);
        root.add("pools", pools);
        root.addProperty("random_sequence", blockId.getNamespace() + ":blocks/" + blockId.getPath());
        return root;
    }

    private static JsonObject buildDropSelfLootTable(Identifier blockId) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "minecraft:block");
        JsonArray pools = new JsonArray();
        JsonObject pool = new JsonObject();
        pool.addProperty("bonus_rolls", 0.0);
        pool.addProperty("rolls", 1.0);
        JsonArray conditions = new JsonArray();
        JsonObject survives = new JsonObject();
        survives.addProperty("condition", "minecraft:survives_explosion");
        conditions.add(survives);
        pool.add("conditions", conditions);
        JsonArray entries = new JsonArray();
        JsonObject item = new JsonObject();
        item.addProperty("type", "minecraft:item");
        item.addProperty("name", blockId.toString());
        entries.add(item);
        pool.add("entries", entries);
        pools.add(pool);
        root.add("pools", pools);
        root.addProperty("random_sequence", blockId.getNamespace() + ":blocks/" + blockId.getPath());
        return root;
    }

    private static JsonObject buildCookingJson(String type, Identifier input, Identifier output, float xp, int time) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", type);
        obj.addProperty("category", "misc");
        obj.addProperty("cookingtime", time);
        obj.addProperty("experience", xp);
        obj.addProperty("ingredient", input.toString());
        JsonObject result = new JsonObject();
        result.addProperty("id", output.toString());
        obj.add("result", result);
        return obj;
    }

    private static JsonObject buildPackingJson(Identifier unpacked, Identifier packed) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "minecraft:crafting_shaped");
        obj.addProperty("category", "misc");
        JsonObject key = new JsonObject();
        key.addProperty("#", unpacked.toString());
        obj.add("key", key);
        JsonArray pattern = new JsonArray();
        pattern.add("###");
        pattern.add("###");
        pattern.add("###");
        obj.add("pattern", pattern);
        JsonObject result = new JsonObject();
        result.addProperty("id", packed.toString());
        obj.add("result", result);
        return obj;
    }

    private static JsonObject buildUnpackingJson(Identifier packed, Identifier unpacked) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "minecraft:crafting_shapeless");
        obj.addProperty("category", "misc");
        JsonArray ingredients = new JsonArray();
        ingredients.add(packed.toString());
        obj.add("ingredients", ingredients);
        JsonObject result = new JsonObject();
        result.addProperty("count", 9);
        result.addProperty("id", unpacked.toString());
        obj.add("result", result);
        return obj;
    }

    private static JsonObject buildSimpleBlockstate(String path) {
        JsonObject root = new JsonObject();
        JsonObject variants = new JsonObject();
        JsonObject def = new JsonObject();
        def.addProperty("model", ReSource.ID + ":block/" + path);
        variants.add("", def);
        root.add("variants", variants);
        return root;
    }

    private static JsonObject buildOreBlockModel(MaterialForm form) {
        JsonObject root = new JsonObject();
        root.addProperty("parent", ReSource.ID + ":block/layered_ore");
        JsonObject textures = new JsonObject();
        textures.addProperty("host_side", form.hostSideTexture());
        textures.addProperty("host_end", form.hostEndTexture());
        textures.addProperty("ore_y", ReSource.ID + ":block/silver_fracture_1");
        textures.addProperty("ore_z", ReSource.ID + ":block/silver_fracture_2");
        textures.addProperty("ore_x", ReSource.ID + ":block/silver_fracture_3");
        root.add("textures", textures);
        return root;
    }

    private static JsonObject buildStorageBlockModel(boolean raw) {
        String base = raw ? "raw_silver_block" : "silver_block";
        JsonObject root = new JsonObject();
        root.addProperty("parent", "minecraft:block/cube_bottom_top");
        JsonObject textures = new JsonObject();
        textures.addProperty("bottom", ReSource.ID + ":block/" + base + "_bottom");
        textures.addProperty("side", ReSource.ID + ":block/" + base + "_side");
        textures.addProperty("top", ReSource.ID + ":block/" + base + "_top");
        root.add("textures", textures);
        return root;
    }

    private static JsonObject buildFlatItemModel(String layer0) {
        JsonObject root = new JsonObject();
        root.addProperty("parent", "minecraft:item/generated");
        JsonObject textures = new JsonObject();
        textures.addProperty("layer0", layer0);
        root.add("textures", textures);
        return root;
    }

    private static JsonObject buildItemModelDef(String modelId, @Nullable Integer colorRgb) {
        JsonObject model = new JsonObject();
        model.addProperty("type", "minecraft:model");
        model.addProperty("model", modelId);
        if (colorRgb != null) {
            JsonArray tints = new JsonArray();
            JsonObject tint = new JsonObject();
            tint.addProperty("type", "minecraft:constant");
            tint.addProperty("value", colorRgb);
            tints.add(tint);
            model.add("tints", tints);
        }
        JsonObject root = new JsonObject();
        root.add("model", model);
        return root;
    }

    private static byte[] jsonBytes(JsonObject object) {
        return (GSON.toJson(object) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static final class MemoryPackResources extends AbstractPackResources {
        private final PackType packType;
        private final byte[] mcmeta;
        private final Map<Identifier, byte[]> files;
        private final Set<String> namespaces;

        MemoryPackResources(PackLocationInfo location, PackType packType, byte[] mcmeta,
                            Map<Identifier, byte[]> files) {
            super(location);
            this.packType = packType;
            this.mcmeta = mcmeta;
            this.files = new LinkedHashMap<>(files);
            Set<String> ns = new TreeSet<>();
            for (Identifier id : files.keySet()) {
                ns.add(id.getNamespace());
            }
            this.namespaces = Set.copyOf(ns);
        }

        @Override
        public @Nullable IoSupplier<InputStream> getRootResource(String... elements) {
            if (elements.length == 1 && PACK_META.equals(elements[0])) {
                return () -> new ByteArrayInputStream(mcmeta);
            }
            return null;
        }

        @Override
        public @Nullable IoSupplier<InputStream> getResource(PackType type, Identifier location) {
            if (type != packType) {
                return null;
            }
            byte[] data = files.get(location);
            return data == null ? null : () -> new ByteArrayInputStream(data);
        }

        @Override
        public void listResources(PackType type, String namespace, String path, ResourceOutput output) {
            if (type != packType || !namespaces.contains(namespace)) {
                return;
            }
            String prefix = path.isEmpty() ? "" : (path.endsWith("/") ? path : path + "/");
            for (var entry : files.entrySet()) {
                Identifier id = entry.getKey();
                if (id.getNamespace().equals(namespace) && id.getPath().startsWith(prefix)) {
                    byte[] data = entry.getValue();
                    output.accept(id, () -> new ByteArrayInputStream(data));
                }
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return type == packType ? namespaces : Set.of();
        }

        @Override
        public void close() {}
    }
}
