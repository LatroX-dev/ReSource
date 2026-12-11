package dev.latrox.resourceunified.pack;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaterialFamiliesTest {
    @Test
    void sharedRequiresMultipleUnprotectedProviders() {
        assertFalse(MaterialFamilies.isShared(Set.of("mekanism"), PackConfig.DEFAULT));
        assertTrue(MaterialFamilies.isShared(Set.of("mekanism", "energizedpower"), PackConfig.DEFAULT));
        assertTrue(MaterialFamilies.isShared(Set.of("rematter", "mekanism"), PackConfig.DEFAULT));
        assertFalse(MaterialFamilies.isShared(Set.of("minecraft", "mekanism"), PackConfig.DEFAULT));
    }

    @Test
    void configuredProtectedModsControlSharedOwnership() {
        PackConfig rematterProtected = PackConfig.parse("""
            {"schema_version": 1, "protected_mods": ["rematter"]}
            """, "rematter", Set.of());
        assertFalse(MaterialFamilies.isShared(Set.of("rematter", "mekanism"), rematterProtected));
        assertFalse(MaterialFamilies.isShared(Set.of("minecraft", "mekanism"), rematterProtected));

        PackConfig customProtected = PackConfig.parse("""
            {"schema_version": 1, "protected_mods": ["create"]}
            """, "custom", Set.of());
        assertFalse(MaterialFamilies.isShared(Set.of("create", "mekanism"), customProtected));
        assertTrue(MaterialFamilies.isShared(Set.of("oritech", "mekanism"), customProtected));
    }

    @Test
    void singleProviderOresOptInStillRespectsProtectedModsAndVanilla() {
        assertFalse(MaterialFamilies.isUnifiableOreFamily(Set.of("mekanism"), PackConfig.DEFAULT));
        assertTrue(MaterialFamilies.isUnifiableOreFamily(Set.of("mekanism", "energizedpower"), PackConfig.DEFAULT));

        PackConfig singleOre = PackConfig.parse("""
            {"schema_version": 1, "unify_single_provider_ores": true, "protected_mods": ["rematter"]}
            """, "single-ore", Set.of());
        assertTrue(MaterialFamilies.isUnifiableOreFamily(Set.of("mekanism"), singleOre));
        assertFalse(MaterialFamilies.isUnifiableOreFamily(Set.of("minecraft"), singleOre));
        assertFalse(MaterialFamilies.isUnifiableOreFamily(Set.of("rematter"), singleOre));
        assertFalse(MaterialFamilies.isUnifiableOreFamily(Set.of("rematter", "mekanism"), singleOre));
        assertFalse(MaterialFamilies.isUnifiableOreFamily(Set.of(), singleOre));
    }

    @Test
    void customMaterialWithBuiltInPrefixIsClassifiedAccuratelyInFamilyAndInspect() {
        PackConfig prev = PackConfig.active();
        try {
            PackConfig custom = PackConfig.parse("""
                {
                  "schema_version": 1,
                  "materials": [
                    {
                      "id": "tin_alloy",
                      "display_name": "Tin Alloy",
                      "forms": ["ore", "deepslate_ore", "ingot", "block"]
                    }
                  ]
                }
                """, "custom-tin-alloy", Set.of());
            PackConfig.setActive(custom);

            var customIngot = net.minecraft.resources.Identifier.parse("resourceunified:tin_alloy_ingot");
            var customOre = net.minecraft.resources.Identifier.parse("resourceunified:deepslate_tin_alloy_ore");
            assertEquals("tin_alloy", MaterialFamilies.family(customIngot));
            assertEquals("tin_alloy", MaterialFamilies.family(customOre));

            assertTrue(PackGameplayHooks.matchesMaterialInspect(customIngot, "tin_alloy"));
            assertFalse(PackGameplayHooks.matchesMaterialInspect(customIngot, "tin"));
            assertFalse(PackGameplayHooks.matchesMaterialInspect(
                net.minecraft.resources.Identifier.parse("othermod:tin_alloy_ingot"), "tin"));
            assertTrue(PackGameplayHooks.matchesMaterialInspect(
                net.minecraft.resources.Identifier.parse("mekanism:ingot_tin"), "tin"));
            assertTrue(PackGameplayHooks.matchesMaterialInspect(
                net.minecraft.resources.Identifier.parse("othermod:ingots/tin"), "tin"));
        } finally {
            PackConfig.setActive(prev);
        }
    }

    @Test
    void mergePrimaryOwnersUnitesRawAndRefinedProviders() {
        var raw = java.util.Map.of("iridium", Set.of("ftbic"), "tin", Set.of("mekanism"));
        var refined = java.util.Map.of(
            "iridium", Set.of("ftbic", "infinity_nexus_mod"),
            "steel", Set.of("mekanism", "oritech"));
        var merged = MaterialFamilies.mergePrimaryOwners(raw, refined);

        assertEquals(Set.of("ftbic", "infinity_nexus_mod"), merged.get("iridium"));
        assertTrue(MaterialFamilies.isShared(merged.get("iridium"), PackConfig.DEFAULT));
        assertEquals(Set.of("mekanism"), merged.get("tin"));
        assertEquals(Set.of("mekanism", "oritech"), merged.get("steel"));
    }

    @Test
    void isOreFormDistinguishesOresAndDepositsFromDerivedForms() {
        assertTrue(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:tin_ore")));
        assertTrue(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:deepslate_tin_ore")));
        assertTrue(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:salt_deposit")));
        assertFalse(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:copper_dust")));
        assertFalse(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:copper_plate")));
        assertFalse(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:charcoal_block")));
        assertFalse(MaterialFamilies.isOreForm(net.minecraft.resources.Identifier.parse("resourceunified:silicon_block")));
    }
}
