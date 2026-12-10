package dev.latrox.resourceunified.api;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReSourceApiTest {
    @Test
    void metadataAndNullabilityContractsHoldWithoutRunningServer() {
        assertEquals("resourceunified", ReSourceApi.MOD_ID);
        assertEquals(1, ReSourceApi.API_VERSION);
        assertEquals("default", ReSourceApi.activeProfileId());

        assertTrue(ReSourceApi.isProtectedNamespace("minecraft"));
        assertFalse(ReSourceApi.isProtectedNamespace(null));
        assertFalse(ReSourceApi.isProtectedNamespace("mekanism"));

        assertTrue(ReSourceApi.activeReplacements().isEmpty());
        assertTrue(ReSourceApi.activeForms().isEmpty());
        assertTrue(ReSourceApi.activeOreGeneration().isEmpty());

        Identifier tin = Identifier.parse("mekanism:ingot_tin");
        assertFalse(ReSourceApi.isReplaced(tin));
        assertEquals(tin, ReSourceApi.canonicalItemId(tin));

        assertThrows(NullPointerException.class, () -> ReSourceApi.isReplaced(null));
        assertThrows(NullPointerException.class, () -> ReSourceApi.canonicalItemId(null));
        assertThrows(NullPointerException.class, () -> ReSourceApi.canonicalItem(null));
        assertThrows(NullPointerException.class, () -> ReSourceApi.resolveCanonical(null));
    }

    @Test
    void oreGenerationInfoValidatesNonNullFields() {
        Identifier ore = Identifier.parse("resourceunified:tin_ore");
        Identifier drop = Identifier.parse("resourceunified:raw_tin");
        Identifier dim = Identifier.parse("minecraft:overworld");
        var info = new ReSourceApi.OreGenerationInfo(ore, drop, dim, -16, 48, "trapezoid", "Overworld Y -16..48");
        assertEquals(ore, info.oreBlock());
        assertEquals(drop, info.dropItem());
        assertEquals(dim, info.dimension());

        assertThrows(NullPointerException.class, () -> new ReSourceApi.OreGenerationInfo(null, drop, dim, 0, 10, "uniform", "s"));
        assertThrows(NullPointerException.class, () -> new ReSourceApi.OreGenerationInfo(ore, null, dim, 0, 10, "uniform", "s"));
        assertThrows(NullPointerException.class, () -> new ReSourceApi.OreGenerationInfo(ore, drop, null, 0, 10, "uniform", "s"));
        assertThrows(NullPointerException.class, () -> new ReSourceApi.OreGenerationInfo(ore, drop, dim, 0, 10, null, "s"));
        assertThrows(NullPointerException.class, () -> new ReSourceApi.OreGenerationInfo(ore, drop, dim, 0, 10, "uniform", null));
    }
}
