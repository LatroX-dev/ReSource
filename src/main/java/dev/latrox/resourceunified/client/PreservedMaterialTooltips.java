package dev.latrox.resourceunified.client;

import dev.latrox.resourceunified.ReSource;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

/**
 * Adds clear recovery tooltips to preserved material carriers and stored migration parcels
 * so players immediately see the original item ID and supplier mod.
 */
@EventBusSubscriber(modid = ReSource.ID, value = Dist.CLIENT)
public final class PreservedMaterialTooltips {
    private static final Identifier PRESERVED_MATERIAL =
        Identifier.fromNamespaceAndPath(ReSource.ID, "preserved_material");
    private static final String STORED_PARCEL_KEY = "resourceunified:stored_material_v1";

    private PreservedMaterialTooltips() {}

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        if (stack.isEmpty()) {
            return;
        }
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData == null || customData.isEmpty()) {
            return;
        }
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        boolean isPreservedCarrier = PRESERVED_MATERIAL.equals(itemId) && customData.contains(PRESERVED_MATERIAL.toString());
        boolean hasStoredParcel = customData.contains(STORED_PARCEL_KEY);
        if (!isPreservedCarrier && !hasStoredParcel) {
            return;
        }
        CompoundTag root = customData.copyTag();

        if (isPreservedCarrier) {
            CompoundTag payload = root.getCompoundOrEmpty(PRESERVED_MATERIAL.toString());
            CompoundTag original = payload.getCompoundOrEmpty("original");
            String origId = original.getStringOr("id", "");
            if (!origId.isEmpty()) {
                event.getToolTip().add(Component.translatable(
                    "tooltip.resourceunified.preserved_material.original", origId)
                    .withStyle(ChatFormatting.GRAY));
                int colon = origId.indexOf(':');
                if (colon > 0) {
                    String modNs = origId.substring(0, colon);
                    if (!ReSource.ID.equals(modNs)) {
                        event.getToolTip().add(Component.translatable(
                            "tooltip.resourceunified.preserved_material.restore_hint", modNs)
                            .withStyle(ChatFormatting.DARK_GRAY));
                    }
                }
                if (payload.getBooleanOr("sealed", false)) {
                    int sealedCount = original.getIntOr("count", 0);
                    if (sealedCount > 0) {
                        event.getToolTip().add(Component.translatable(
                            "tooltip.resourceunified.preserved_material.sealed_count", sealedCount)
                            .withStyle(ChatFormatting.GOLD));
                    }
                }
            }
            return;
        }

        if (root.contains(STORED_PARCEL_KEY)) {
            CompoundTag stored = root.getCompoundOrEmpty(STORED_PARCEL_KEY);
            String origId = stored.getStringOr("id", "");
            int sealedCount = stored.getIntOr("sealed_count", 0);
            if (PRESERVED_MATERIAL.toString().equals(origId)) {
                CompoundTag nestedPayload = stored.getCompoundOrEmpty("components")
                    .getCompoundOrEmpty("minecraft:custom_data")
                    .getCompoundOrEmpty(PRESERVED_MATERIAL.toString());
                CompoundTag nestedOrig = nestedPayload.getCompoundOrEmpty("original");
                String unwrappedId = nestedOrig.getStringOr("id", "");
                if (!unwrappedId.isEmpty()) {
                    origId = unwrappedId;
                }
                if (sealedCount <= 0 && nestedPayload.getBooleanOr("sealed", false)) {
                    sealedCount = nestedOrig.getIntOr("count", 0);
                }
            }
            if (!origId.isEmpty()) {
                event.getToolTip().add(Component.translatable(
                    "tooltip.resourceunified.preserved_material.original", origId)
                    .withStyle(ChatFormatting.GRAY));
                int colon = origId.indexOf(':');
                if (colon > 0) {
                    String modNs = origId.substring(0, colon);
                    if (!ReSource.ID.equals(modNs)) {
                        event.getToolTip().add(Component.translatable(
                            "tooltip.resourceunified.preserved_material.restore_hint", modNs)
                            .withStyle(ChatFormatting.DARK_GRAY));
                    }
                }
                if (sealedCount > 0) {
                    event.getToolTip().add(Component.translatable(
                        "tooltip.resourceunified.preserved_material.sealed_count", sealedCount)
                        .withStyle(ChatFormatting.GOLD));
                }
            }
        }
    }
}
