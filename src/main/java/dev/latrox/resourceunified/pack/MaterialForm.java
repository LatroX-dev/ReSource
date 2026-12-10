package dev.latrox.resourceunified.pack;

import dev.latrox.resourceunified.ReSource;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Canonical material forms that a pack configuration can declare before registry freeze
 * or reference in supplier selection rules.
 */
public enum MaterialForm {
    ORE("ore", "%s_ore", "%s Ore", "ores", Kind.ORE, "stone", "minecraft:block/stone", "minecraft:block/stone", null),
    DEEPSLATE_ORE("deepslate_ore", "deepslate_%s_ore", "Deepslate %s Ore", "ores", Kind.ORE, "deepslate",
        "minecraft:block/deepslate", "minecraft:block/deepslate_top", null),
    NETHER_ORE("nether_ore", "nether_%s_ore", "Nether %s Ore", "ores", Kind.ORE, "netherrack",
        "minecraft:block/netherrack", "minecraft:block/netherrack", null),
    END_ORE("end_ore", "end_%s_ore", "End %s Ore", "ores", Kind.ORE, "end_stone",
        "minecraft:block/end_stone", "minecraft:block/end_stone", null),
    RAW("raw", "raw_%s", "Raw %s", "raw_materials", Kind.ITEM, null, null, null, "resourceunified:item/raw_silver"),
    RAW_BLOCK("raw_block", "raw_%s_block", "Block of Raw %s", "storage_blocks", Kind.STORAGE_BLOCK, null, null, null, null),
    INGOT("ingot", "%s_ingot", "%s Ingot", "ingots", Kind.ITEM, null, null, null, "resourceunified:item/silver_ingot"),
    GEM("gem", "%s_gem", "%s Gem", "gems", Kind.ITEM, null, null, null, "resourceunified:item/silver_processing_gem"),
    NUGGET("nugget", "%s_nugget", "%s Nugget", "nuggets", Kind.ITEM, null, null, null, "resourceunified:item/silver_nugget"),
    DUST("dust", "%s_dust", "%s Dust", "dusts", Kind.ITEM, null, null, null, "resourceunified:item/silver_dust"),
    SMALL_DUST("small_dust", "%s_small_dust", "Small Pile of %s Dust", "small_dusts", Kind.ITEM, null, null, null,
        "resourceunified:item/nickel_small_dust"),
    TINY_DUST("tiny_dust", "%s_tiny_dust", "Tiny Pile of %s Dust", "tiny_dusts", Kind.ITEM, null, null, null,
        "resourceunified:item/silver_tiny_dust"),
    PLATE("plate", "%s_plate", "%s Plate", "plates", Kind.ITEM, null, null, null, "resourceunified:item/silver_plate"),
    ROD("rod", "%s_rod", "%s Rod", "rods", Kind.ITEM, null, null, null, "resourceunified:item/silver_rod"),
    WIRE("wire", "%s_wire", "%s Wire", "wires", Kind.ITEM, null, null, null, "resourceunified:item/silver_wire"),
    GEAR("gear", "%s_gear", "%s Gear", "gears", Kind.ITEM, null, null, null, "resourceunified:item/silver_gear"),
    SCREW("screw", "%s_screw", "%s Screw", "screws", Kind.ITEM, null, null, null, "resourceunified:item/silver_screw"),
    BLOCK("block", "%s_block", "Block of %s", "storage_blocks", Kind.STORAGE_BLOCK, null, null, null, null);

    public enum Kind {
        ORE,
        STORAGE_BLOCK,
        ITEM
    }

    private static final Map<String, MaterialForm> BY_KEY = new LinkedHashMap<>();

    static {
        for (MaterialForm form : values()) {
            BY_KEY.put(form.key, form);
        }
    }

    private final String key;
    private final String pathTemplate;
    private final String displayTemplate;
    private final String commonTagCategory;
    private final Kind kind;
    private final @Nullable String hostTagSuffix;
    private final @Nullable String hostSideTexture;
    private final @Nullable String hostEndTexture;
    private final @Nullable String fallbackItemTexture;

    MaterialForm(String key, String pathTemplate, String displayTemplate, String commonTagCategory,
                 Kind kind, @Nullable String hostTagSuffix, @Nullable String hostSideTexture,
                 @Nullable String hostEndTexture, @Nullable String fallbackItemTexture) {
        this.key = key;
        this.pathTemplate = pathTemplate;
        this.displayTemplate = displayTemplate;
        this.commonTagCategory = commonTagCategory;
        this.kind = kind;
        this.hostTagSuffix = hostTagSuffix;
        this.hostSideTexture = hostSideTexture;
        this.hostEndTexture = hostEndTexture;
        this.fallbackItemTexture = fallbackItemTexture;
    }

    public static Optional<MaterialForm> byKey(String key) {
        return Optional.ofNullable(BY_KEY.get(key.toLowerCase(Locale.ROOT)));
    }

    public static String validKeysSummary() {
        return String.join(", ", BY_KEY.keySet());
    }

    public String key() {
        return key;
    }

    public Kind kind() {
        return kind;
    }

    public boolean isBlock() {
        return kind == Kind.ORE || kind == Kind.STORAGE_BLOCK;
    }

    public boolean isOre() {
        return kind == Kind.ORE;
    }

    public boolean isStorageBlock() {
        return kind == Kind.STORAGE_BLOCK;
    }

    public String registryPath(String materialId) {
        return pathTemplate.formatted(materialId);
    }

    public Identifier defaultId(String materialId) {
        return Identifier.fromNamespaceAndPath(ReSource.ID, registryPath(materialId));
    }

    public String displayName(String materialDisplayName) {
        return displayTemplate.formatted(materialDisplayName);
    }

    public String commonTagCategory() {
        return commonTagCategory;
    }

    public String commonTagLeaf(String materialId) {
        return this == RAW_BLOCK ? "raw_" + materialId : materialId;
    }

    public Identifier commonTagId(String materialId) {
        return Identifier.fromNamespaceAndPath("c", commonTagCategory + "/" + commonTagLeaf(materialId));
    }

    public Identifier commonCategoryTagId() {
        return Identifier.fromNamespaceAndPath("c", commonTagCategory);
    }

    public @Nullable String hostTagSuffix() {
        return hostTagSuffix;
    }

    public @Nullable String hostSideTexture() {
        return hostSideTexture;
    }

    public @Nullable String hostEndTexture() {
        return hostEndTexture;
    }

    public @Nullable String fallbackItemTexture() {
        return fallbackItemTexture;
    }
}
