package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.latrox.resourceunified.migration.ProviderRetirement;
import java.util.List;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PackRepository.class)
abstract class RetainedPackSelectionMixin {
    @ModifyReturnValue(method = "rebuildSelected", at = @At("RETURN"))
    private List<Pack> resourceunified$useThisWorldsProviders(List<Pack> packs) {
        return ProviderRetirement.selectWorldPack(packs);
    }
}
