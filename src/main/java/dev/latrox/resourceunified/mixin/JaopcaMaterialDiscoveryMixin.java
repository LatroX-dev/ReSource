package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.latrox.resourceunified.migration.RetirementPolicy;
import java.util.List;
import net.neoforged.neoforgespi.language.IModFileInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Keep the supplier's pre-install material registry intact until its saved stacks have been converted. */
@Pseudo
@Mixin(targets = "thelm.jaopca.data.DataCollector", remap = false)
abstract class JaopcaMaterialDiscoveryMixin {
    @ModifyExpressionValue(method = "collectData",
        at = @At(value = "INVOKE", target = "Lnet/neoforged/fml/ModList;getModFiles()Ljava/util/List;"),
        require = 0)
    private static List<IModFileInfo> resourceunified$originalMaterialSources(List<IModFileInfo> files) {
        if (!RetirementPolicy.providers().contains("jaopca")) return files;
        return files.stream().filter(file -> file.getMods().stream()
            .noneMatch(mod -> mod.getModId().equals("resourceunified"))).toList();
    }
}
