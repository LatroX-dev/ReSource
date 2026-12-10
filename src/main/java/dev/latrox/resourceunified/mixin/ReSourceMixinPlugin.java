package dev.latrox.resourceunified.mixin;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

/** Guards optional third-party integration mixins so standalone installations load cleanly without log noise. */
public final class ReSourceMixinPlugin implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (isOptionalTarget(targetClassName)) {
            return classPresent(targetClassName);
        }
        return true;
    }

    private static boolean isOptionalTarget(String targetClassName) {
        return targetClassName.startsWith("dev.emi.emi.")
            || targetClassName.startsWith("thelm.jaopca.")
            || targetClassName.startsWith("com.sts15.enderdrives.")
            || targetClassName.startsWith("mekanism.")
            || targetClassName.startsWith("com.unrealdinnerbone.jamd.");
    }

    private static boolean classPresent(String className) {
        try {
            return MixinService.getService().getBytecodeProvider()
                .getClassNode(className, true, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES) != null;
        } catch (ClassNotFoundException | IOException absent) {
            return false;
        }
    }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
