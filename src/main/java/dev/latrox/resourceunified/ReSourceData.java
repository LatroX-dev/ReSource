package dev.latrox.resourceunified;

import dev.latrox.resourceunified.migration.ui.MigrationUiText;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.PackOutput;
import net.minecraft.data.loot.BlockLootSubProvider;
import net.minecraft.data.loot.LootTableProvider;
import net.minecraft.data.tags.TagsProvider;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagBuilder;
import net.minecraft.tags.TagKey;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.data.LanguageProvider;
import net.neoforged.neoforge.data.event.GatherDataEvent;

@EventBusSubscriber(modid = ReSource.ID, value = Dist.CLIENT)
public final class ReSourceData {
    @SubscribeEvent
    public static void gather(GatherDataEvent.Client event) {
        OreWorldgen.generate(event);
        event.createProvider(MaterialModels::new);
        MaterialRecipes.generate(event);
        event.createProvider((output, lookup) -> new MaterialTags<>(output, lookup, Registries.BLOCK));
        event.createProvider((output, lookup) -> new MaterialTags<>(output, lookup, Registries.ITEM));
        event.createProvider(output -> new LanguageProvider(output, ReSource.ID, "en_us") {
            @Override
            protected void addTranslations() {
                MigrationUiText.addEnglish(this::add);
                add("block.resourceunified.preserved_ore", "Preserved Ore");
                add("item.resourceunified.preserved_material", "Preserved Material");
                add("item.resourceunified.preserved_material.named", "Preserved material (%s)");
                add("item.resourceunified.stored_material", "Stored material: %s");
                add("tooltip.resourceunified.preserved_material.original", "Original item: %s");
                add("tooltip.resourceunified.preserved_material.restore_hint", "Restores automatically when '%s' is installed.");
                add("tooltip.resourceunified.preserved_material.sealed_count", "Sealed stack: %s items");
                add("emi.category.resourceunified.ore_generation", "Ore Generation");
                add("jei.category.resourceunified.ore_generation", "Ore Generation");
                add("screen.resourceunified.config.title", "ReSource Configuration");
                add("screen.resourceunified.config.summary", "Profile: %s | Replacements: %s | Worldgen Rules: %s");
                add("screen.resourceunified.config.summary_remote", "Connected to remote server | Synced Replacements: %s");
                add("screen.resourceunified.config.subtitle", "Changes are saved to config/resourceunified/pack.json (restart required for registry/worldgen changes).");
                add("screen.resourceunified.config.subtitle_remote", "Server unification rules are controlled by the connected server. Only local viewer toggles are saved.");
                add("screen.resourceunified.config.server_controlled_tooltip", "Controlled by the connected multiplayer server.");
                add("screen.resourceunified.config.search_aliases_tooltip", "Updates immediately in EMI. In JEI, run /reload or rejoin to refresh search aliases.");
                add("screen.resourceunified.config.unification_mode", "Unification Mode");
                add("screen.resourceunified.config.unify_single_provider_ores", "Unify Single-Provider Ores");
                add("screen.resourceunified.config.deduplicate_recipes", "Deduplicate Recipes");
                add("screen.resourceunified.config.emi_hide_replaced", "Hide Replaced Items (EMI/JEI)");
                add("screen.resourceunified.config.emi_canonicalize_slots", "Canonicalize Viewer Slots (EMI)");
                add("screen.resourceunified.config.emi_search_aliases", "Search Aliases (EMI/JEI)");
                add("screen.resourceunified.config.emi_worldgen_pages", "Live Ore Generation Pages");
                add("screen.resourceunified.config.save", "Save");
                add("screen.resourceunified.config.saved", "Saved to pack.json");
                add("screen.resourceunified.config.save_failed", "Save failed: %s");
                for (var entry : ReSource.EXTENDED.entries()) {
                    addItem(entry.item(), entry.label());
                }
                for (ReSource.OreFamily ore : ReSource.ORES) {
                    addBlock(ore.stone(), ore.name() + " Ore");
                    addBlock(ore.deepslate(), "Deepslate " + ore.name() + " Ore");
                    addItem(ore.raw(), "Raw " + ore.name());
                }
                ReSource.MATERIALS.ingredients().forEach(form -> addItem(form.item(), form.name()));
                ReSource.MATERIALS.storage().forEach(form -> addBlock(form.block(), form.name()));
            }
        });
        event.createProvider((output, lookup) -> new LootTableProvider(output, Set.of(),
            List.of(new LootTableProvider.SubProviderEntry(OreLoot::new, LootContextParamSets.BLOCK)), lookup));
    }

    // Ores and storage blocks share their identifiers with their BlockItems.
    private static final class MaterialTags<T> extends TagsProvider<T> {
        private final Set<String> addedElements = new HashSet<>();
        private final Set<String> addedTags = new HashSet<>();

        MaterialTags(PackOutput output, CompletableFuture<HolderLookup.Provider> lookup,
                ResourceKey<? extends Registry<T>> registry) {
            super(output, registry, lookup, ReSource.ID);
        }

        private TagBuilder common(String path) {
            return getOrCreateRawBuilder(TagKey.create(registryKey, Identifier.fromNamespaceAndPath("c", path)));
        }

        private void addUniqueElement(String tagPath, Identifier entry) {
            if (addedElements.add(tagPath + "|" + entry)) {
                common(tagPath).addElement(entry);
            }
        }

        private void addUniqueTag(String parentPath, Identifier childTag) {
            if (addedTags.add(parentPath + "|#" + childTag)) {
                common(parentPath).addTag(childTag);
            }
        }

        private void addMaterial(String category, String material, Identifier... entries) {
            var tag = Identifier.fromNamespaceAndPath("c", category + "/" + material);
            for (Identifier entry : entries) {
                addUniqueElement(tag.getPath(), entry);
            }
            addUniqueTag(category, tag);
        }

        @Override
        protected void addTags(HolderLookup.Provider lookup) {
            try (var stream = Objects.requireNonNull(ReSourceData.class.getResourceAsStream("/resourceunified/material_tags.tsv"));
                 var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    String[] fields = line.split("\t");
                    if (fields[0].equals("block") || registryKey.equals(Registries.ITEM)) {
                        addMaterial(fields[1], fields[2], Identifier.parse(fields[3]));
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Unable to read material tags", e);
            }
            for (ReSource.OreFamily ore : ReSource.ORES) {
                String metal = ore.id();
                var stone = ore.stone().getId();
                var deepslate = ore.deepslate().getId();
                addMaterial("ores", metal, stone, deepslate);
                addUniqueElement("ores_in_ground/stone", stone);
                addUniqueElement("ores_in_ground/deepslate", deepslate);
                addUniqueElement("ore_rates/singular", stone);
                addUniqueElement("ore_rates/singular", deepslate);

                var raw = ore.raw().getId();
                addMaterial("storage_blocks", metal, stone.withPath(metal + "_block"));
                addMaterial("storage_blocks", raw.getPath(), raw.withSuffix("_block"));
                if (registryKey.equals(Registries.ITEM)) {
                    addMaterial("raw_materials", metal, raw);
                    for (String form : List.of("ingot", "nugget", "dust", "plate", "rod", "wire", "gear", "screw")) {
                        addMaterial(form + "s", metal, stone.withPath(metal + "_" + form));
                    }
                }
            }
        }
    }

    private static final class OreLoot extends BlockLootSubProvider {
        OreLoot(HolderLookup.Provider lookup) {
            super(Set.of(), FeatureFlags.REGISTRY.allFlags(), lookup);
        }

        @Override
        protected Iterable<Block> getKnownBlocks() {
            return Stream.concat(
                ReSource.ORES.stream().flatMap(ore -> Stream.of(ore.stone().get(), ore.deepslate().get())),
                ReSource.MATERIALS.storage().stream().map(form -> form.block().get())
            ).toList();
        }

        @Override
        protected void generate() {
            for (ReSource.OreFamily ore : ReSource.ORES) {
                add(ore.stone().get(), createOreDrop(ore.stone().get(), ore.raw().get()));
                add(ore.deepslate().get(), createOreDrop(ore.deepslate().get(), ore.raw().get()));
            }
            ReSource.MATERIALS.storage().forEach(form -> dropSelf(form.block().get()));
        }
    }
}
