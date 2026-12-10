package dev.latrox.resourceunified;

import com.mojang.serialization.MapCodec;
import dev.latrox.resourceunified.pack.MaterialFamilies;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep.Decoration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.common.world.ModifiableBiomeInfo;

record ProviderOreFeatures(String material, HolderSet<Biome> biomes, HolderSet<PlacedFeature> features,
                           Decoration step) implements BiomeModifier {
    static final MapCodec<ProviderOreFeatures> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        ExtraCodecs.RESOURCE_PATH_CODEC.fieldOf("material").forGetter(ProviderOreFeatures::material),
        Biome.LIST_CODEC.fieldOf("biomes").forGetter(ProviderOreFeatures::biomes),
        PlacedFeature.LIST_CODEC.fieldOf("features").forGetter(ProviderOreFeatures::features),
        Decoration.CODEC.fieldOf("step").forGetter(ProviderOreFeatures::step)
    ).apply(instance, ProviderOreFeatures::new));

    @Override
    public void modify(Holder<Biome> biome, Phase phase, ModifiableBiomeInfo.BiomeInfo.Builder builder) {
        if (phase == Phase.ADD && biomes.contains(biome)
                && biome.is(TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(ReSource.ID, "extra_deposits/" + material)))
                && hasOreProvider()) {
            features.forEach(feature -> builder.getGenerationSettings().addFeature(step, feature));
        }
    }

    private boolean hasOreProvider() {
        var extraSources = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(ReSource.ID, "ore_sources/" + material));
        boolean hasExternalSource = BuiltInRegistries.BLOCK.get(extraSources)
            .map(set -> set.stream().anyMatch(h -> !ReSource.ID.equals(BuiltInRegistries.BLOCK.getKey(h.value()).getNamespace())))
            .orElse(false);
        return hasExternalSource || MaterialFamilies.unifiableOreFamilies(null, null).contains(material);
    }

    @Override
    public MapCodec<ProviderOreFeatures> codec() {
        return CODEC;
    }
}
