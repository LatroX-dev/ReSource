package dev.latrox.resourceunified.migration;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

/** Resolves saved terrain references before vanilla can decode a missing block as air. */
public final class SavedOreStates {
    private SavedOreStates() {}

    public static void restore(CompoundTag chunk) {
        boolean terrainChanged = PreservedOreTerrain.prepare(chunk);
        if (chunk.get("sections") instanceof ListTag sections) {
            for (Tag entry : sections) {
                if (entry instanceof CompoundTag section && section.get("block_states") instanceof CompoundTag states) {
                    // Keep the palette slots, packed indices and state properties intact. This
                    // also works when an old and a current ID already occupy separate slots.
                    if (states.get("palette") instanceof ListTag palette) {
                        for (Tag state : palette) {
                            if (!(state instanceof CompoundTag value)) continue;
                            String old = value.getStringOr("Name", "");
                            String target = MissingOreMappings.replacement(old);
                            if (target != null && !MissingOreMappings.PRESERVED_ORE.equals(target) && compatible(value, target)) {
                                value.putString("Name", target);
                                terrainChanged = true;
                            }
                        }
                    }
                }
            }
        }

        if (terrainChanged) {
            chunk.remove("Heightmaps");
            MaterialNbt.invalidateLighting(chunk);
        }
        // A missing entry in vanilla's list codec can discard the other scheduled block ticks.
        replaceTicks(chunk.get("block_ticks"));
        if (chunk.get("UpgradeData") instanceof CompoundTag upgrade) {
            replaceTicks(upgrade.get("neighbor_block_ticks"));
        }
        if (chunk.get("neoforge:attachments") instanceof CompoundTag attachments
            && attachments.get("resourceunified:pending_ore_writes") instanceof CompoundTag pending
            && pending.get("writes") instanceof ListTag writes) {
            for (var marks = writes.iterator(); marks.hasNext();) {
                Tag entry = marks.next();
                if (entry instanceof CompoundTag write) {
                    if (!replaceState(write.get("source")) || !replaceState(write.get("target"))) {
                        // This position now holds the preserved original. A deferred decoration
                        // from the missing provider must not overwrite it on promotion.
                        marks.remove();
                    }
                }
            }
        }
    }

    private static void replaceTicks(Tag tag) {
        if (tag instanceof ListTag ticks) {
            for (Tag entry : ticks) {
                if (entry instanceof CompoundTag tick) {
                    String target = MissingOreMappings.replacement(tick.getStringOr("i", ""));
                    if (target != null) tick.putString("i", target);
                }
            }
        }
    }

    public static boolean compatible(CompoundTag state, String target) {
        Tag properties = state.get("Properties");
        if (properties == null) return true;
        Identifier id = Identifier.tryParse(target);
        return id != null && properties instanceof CompoundTag compound
            && MaterialOrigins.BUILT_IN.hasBlock(id) && MaterialOrigins.BUILT_IN.blockRetainsProperties(id, compound);
    }

    private static boolean replaceState(Tag tag) {
        if (tag instanceof CompoundTag state) {
            String replacement = MissingOreMappings.replacement(state.getStringOr("Name", ""));
            if (replacement != null) {
                if (MissingOreMappings.PRESERVED_ORE.equals(replacement) || !compatible(state, replacement)) return false;
                state.putString("Name", replacement);
            }
        }
        return true;
    }
}
