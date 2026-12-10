package dev.latrox.resourceunified;

import static net.minecraft.world.level.levelgen.VerticalAnchor.aboveBottom;
import static net.minecraft.world.level.levelgen.VerticalAnchor.absolute;
import static net.minecraft.world.level.levelgen.placement.HeightRangePlacement.triangle;
import static net.minecraft.world.level.levelgen.placement.HeightRangePlacement.uniform;

import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.tags.BiomeTagsProvider;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.features.FeatureUtils;
import net.minecraft.data.worldgen.placement.PlacementUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.data.event.GatherDataEvent;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

final class OreWorldgen {
    private enum Host { BOTH, STONE, DEEPSLATE }

    private record Vein(String suffix, int tries, int size, HeightRangePlacement height, Host host,
                        float discardOnAirExposure) {
        static Vein triangular(String suffix, int tries, int size, int min, int max) {
            return new Vein(suffix, tries, size, triangle(absolute(min), absolute(max)), Host.BOTH, 0);
        }

        static Vein spread(String suffix, int tries, int size, int min, int max) {
            return new Vein(suffix, tries, size, uniform(absolute(min), absolute(max)), Host.BOTH, 0);
        }
    }

    private record Distribution(ReSource.OreFamily ore, boolean includeCommonOverworld, List<Vein> veins) {
        TagKey<Biome> biomes() {
            return TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(ReSource.ID, "has_ore/" + ore.id()));
        }

        Identifier featureId(Vein vein) {
            return ore.stone().getId().withSuffix(vein.suffix());
        }
    }

    private static final List<Distribution> DISTRIBUTIONS = List.of(
        new Distribution(ReSource.SILVER, true, List.of(
            Vein.triangular("_small", 16, 4, -24, 88),
            Vein.triangular("_large", 10, 8, -32, 64),
            new Vein("_stone", 7, 5, triangle(absolute(-8), absolute(92)), Host.STONE, 0),
            new Vein("_deepslate", 10, 10, triangle(absolute(-56), absolute(8)), Host.DEEPSLATE, 0),
            new Vein("_buried", 3, 9, triangle(absolute(-32), absolute(15)), Host.BOTH, 0.5F),
            Vein.spread("_scattered", 12, 9, -64, 80))),
        new Distribution(ReSource.TIN, true, List.of(
            Vein.triangular("_small", 14, 4, -20, 94),
            Vein.triangular("_large", 12, 9, -32, 72),
            Vein.triangular("_upper", 90, 9, 80, 384),
            Vein.triangular("_shallow", 16, 8, 25, 80),
            Vein.triangular("_middle", 10, 9, -24, 56),
            Vein.spread("_scattered_small", 10, 4, -64, 72),
            Vein.spread("_scattered", 12, 9, -64, 80))),
        new Distribution(ReSource.LEAD, true, List.of(
            new Vein("", 8, 9, triangle(aboveBottom(-24), absolute(64)), Host.BOTH, 0.25F),
            Vein.triangular("_upper", 90, 9, 80, 384),
            Vein.triangular("_large", 6, 16, -64, 72),
            Vein.triangular("_middle", 10, 9, -24, 56),
            Vein.spread("_scattered_small", 10, 4, -64, 72),
            Vein.spread("_scattered", 12, 9, -64, 80))),
        new Distribution(ReSource.NICKEL, false, List.of(
            Vein.triangular("", 4, 16, -65, 40),
            Vein.triangular("_middle", 10, 9, -24, 56),
            Vein.spread("_scattered_small", 10, 4, -64, 72),
            Vein.spread("_scattered", 12, 9, -64, 80))));

    static void generate(GatherDataEvent.Client event) {
        event.createDatapackRegistryObjects(new RegistrySetBuilder()
            .add(Registries.CONFIGURED_FEATURE, OreWorldgen::configuredFeatures)
            .add(Registries.PLACED_FEATURE, OreWorldgen::placedFeatures)
            .add(NeoForgeRegistries.Keys.BIOME_MODIFIERS, OreWorldgen::biomeModifiers));
        event.createProvider((output, lookup) -> new BiomeTagsProvider(output, lookup, ReSource.ID) {
            @Override
            protected void addTags(HolderLookup.Provider registries) {
                for (Distribution distribution : DISTRIBUTIONS) {
                    var biomes = tag(distribution.biomes()).addTag(BiomeTags.IS_OVERWORLD);
                    if (distribution.includeCommonOverworld()) {
                        biomes.addOptionalTag(Tags.Biomes.IS_OVERWORLD);
                    }
                }
            }
        });
    }

    private static void configuredFeatures(BootstrapContext<ConfiguredFeature<?, ?>> context) {
        var stone = new TagMatchTest(BlockTags.STONE_ORE_REPLACEABLES);
        var deepslate = new TagMatchTest(BlockTags.DEEPSLATE_ORE_REPLACEABLES);
        for (Distribution distribution : DISTRIBUTIONS) {
            var stoneTarget = OreConfiguration.target(stone, distribution.ore().stone().get().defaultBlockState());
            var deepTarget = OreConfiguration.target(deepslate, distribution.ore().deepslate().get().defaultBlockState());
            for (Vein vein : distribution.veins()) {
                var targets = switch (vein.host()) {
                    case BOTH -> List.of(stoneTarget, deepTarget);
                    case STONE -> List.of(stoneTarget);
                    case DEEPSLATE -> List.of(deepTarget);
                };
                var key = ResourceKey.create(Registries.CONFIGURED_FEATURE, distribution.featureId(vein));
                FeatureUtils.register(context, key, Feature.ORE,
                    new OreConfiguration(targets, vein.size(), vein.discardOnAirExposure()));
            }
        }
    }

    private static void placedFeatures(BootstrapContext<PlacedFeature> context) {
        var configured = context.lookup(Registries.CONFIGURED_FEATURE);
        for (Distribution distribution : DISTRIBUTIONS) {
            for (Vein vein : distribution.veins()) {
                var id = distribution.featureId(vein);
                PlacementUtils.register(context, ResourceKey.create(Registries.PLACED_FEATURE, id),
                    configured.getOrThrow(ResourceKey.create(Registries.CONFIGURED_FEATURE, id)),
                    CountPlacement.of(vein.tries()), InSquarePlacement.spread(),
                    vein.height(), BiomeFilter.biome());
            }
        }
    }

    private static void biomeModifiers(BootstrapContext<BiomeModifier> context) {
        var biomes = context.lookup(Registries.BIOME);
        var placed = context.lookup(Registries.PLACED_FEATURE);
        for (Distribution distribution : DISTRIBUTIONS) {
            var features = distribution.veins().stream()
                .map(vein -> placed.getOrThrow(ResourceKey.create(Registries.PLACED_FEATURE, distribution.featureId(vein))))
                .toList();
            var key = ResourceKey.create(NeoForgeRegistries.Keys.BIOME_MODIFIERS,
                distribution.ore().stone().getId().withPrefix("add_"));
            context.register(key, new ProviderOreFeatures(distribution.ore().id(), biomes.getOrThrow(distribution.biomes()),
                HolderSet.direct(features), GenerationStep.Decoration.UNDERGROUND_ORES));
        }
    }
}
