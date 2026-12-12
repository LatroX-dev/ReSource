package dev.latrox.resourceunified.pack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class WorldgenConfigTest {
    private static final Identifier OVERWORLD = Identifier.parse("minecraft:overworld");
    private static final Identifier NETHER = Identifier.parse("minecraft:the_nether");
    private static final Identifier MINING = Identifier.parse("jamd:mining");

    @Test
    void parsesAllSelectorsAndAppliesPrecedenceCleanly() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {
                  "target": "@mekanism",
                  "count_multiplier": 0.5
                },
                {
                  "target": "tin",
                  "enabled": false
                },
                {
                  "target": "mekanism:osmium_ore",
                  "count_multiplier": 2.0,
                  "min_y": -32,
                  "max_y": 24,
                  "dimensions": ["minecraft:overworld"]
                },
                {
                  "target": "#c:ores/uranium",
                  "exclude_dimensions": ["minecraft:the_nether"],
                  "max_y": 0
                }
              ]
            }
            """, "test-worldgen");

        assertEquals(4, cfg.rules().size());
        assertFalse(cfg.isEmpty());

        var tin = cfg.resolve(
            Set.of(Identifier.parse("mekanism:tin_ore"), Identifier.parse("resourceunified:tin_ore")),
            OVERWORLD, (id, tag) -> false);
        assertFalse(tin.enabled());
        assertTrue(tin.modified());

        var osmiumOverworld = cfg.resolve(
            Set.of(Identifier.parse("mekanism:osmium_ore"), Identifier.parse("resourceunified:osmium_ore")),
            OVERWORLD, (id, tag) -> false);
        assertTrue(osmiumOverworld.enabled());
        assertEquals(2.0, osmiumOverworld.countMultiplier(), 1e-9);
        assertEquals(-32, osmiumOverworld.minY());
        assertEquals(24, osmiumOverworld.maxY());

        var osmiumMining = cfg.resolve(
            Set.of(Identifier.parse("mekanism:osmium_ore")),
            MINING, (id, tag) -> false);
        assertFalse(osmiumMining.enabled());

        var uraniumTag = TagKey.create(Registries.BLOCK, Identifier.parse("c:ores/uranium"));
        var uraniumOverworld = cfg.resolve(
            Set.of(Identifier.parse("oritech:uranium_ore")),
            OVERWORLD, (id, tag) -> tag.equals(uraniumTag));
        assertTrue(uraniumOverworld.enabled());
        assertNull(uraniumOverworld.minY());
        assertEquals(0, uraniumOverworld.maxY());

        var uraniumNether = cfg.resolve(
            Set.of(Identifier.parse("oritech:uranium_ore")),
            NETHER, (id, tag) -> tag.equals(uraniumTag));
        assertFalse(uraniumNether.enabled());

        var diamondUnmatched = cfg.resolve(
            Set.of(Identifier.parse("minecraft:diamond_ore")),
            OVERWORLD, (id, tag) -> false);
        assertFalse(diamondUnmatched.modified());
        assertTrue(diamondUnmatched.enabled());
    }

    @Test
    void broadSelectorsSkipTerrainAndRecognizeTaggedOres() {
        for (String selector : new String[] { "*", "@minecraft" }) {
            var cfg = WorldgenConfig.parse("""
                {"schema_version":1,"rules":[{"target":"%s","enabled":false}]}
                """.formatted(selector), "broad");
            for (String path : new String[] { "dirt", "gravel", "granite", "tuff", "diorite", "andesite", "sand" }) {
                var terrain = Set.of(Identifier.withDefaultNamespace(path));
                assertFalse(cfg.resolve(terrain, OVERWORLD, (id, tag) -> false).modified(), path);
            }
            assertFalse(cfg.resolve(Set.of(Identifier.parse("minecraft:ancient_debris")), NETHER,
                (id, tag) -> false).enabled());
            assertFalse(cfg.resolve(Set.of(Identifier.parse("minecraft:tagged_deposit")), OVERWORLD,
                (id, tag) -> tag.location().toString().equals("c:ores")).enabled());
        }
    }

    @Test
    void nativeAndCanonicalAliasesAreResolvedPerHost() {
        var cfg = WorldgenConfig.parse("""
            {"schema_version":1,"rules":[
              {"target":"minecraft:deepslate_iron_ore","enabled":false},
              {"target":"resourceunified:deepslate_tin_ore","enabled":false}]}
            """, "per-output");
        assertTrue(cfg.resolve(Set.of(Identifier.parse("minecraft:iron_ore")), OVERWORLD, (i,t) -> false).enabled());
        assertFalse(cfg.resolve(Set.of(Identifier.parse("minecraft:deepslate_iron_ore")), OVERWORLD, (i,t) -> false).enabled());
        assertTrue(cfg.resolve(Set.of(Identifier.parse("example:tin_ore"), Identifier.parse("resourceunified:tin_ore")),
            OVERWORLD, (i,t) -> false).enabled());
        assertFalse(cfg.resolve(Set.of(Identifier.parse("example:tin_ore"), Identifier.parse("resourceunified:deepslate_tin_ore")),
            OVERWORLD, (i,t) -> false).enabled());
    }

    @Test
    void zeroCountMultiplierDisablesAndGlobalWildcardWorks() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "count_multiplier": 0.75},
                {"target": "lead", "count_multiplier": 0.0}
              ]
            }
            """, "wildcard");

        var iron = cfg.resolve(Set.of(Identifier.parse("minecraft:iron_ore")), OVERWORLD, (id, tag) -> false);
        assertTrue(iron.enabled());
        assertEquals(0.75, iron.countMultiplier(), 1e-9);

        var lead = cfg.resolve(Set.of(Identifier.parse("resourceunified:deepslate_lead_ore")), OVERWORLD, (id, tag) -> false);
        assertFalse(lead.enabled());
        assertEquals(0.0, lead.countMultiplier(), 1e-9);
    }

    @Test
    void rejectsInvalidRulesWithClearDiagnostics(@TempDir Path tempDir) {
        assertThrows(PackValidationException.class, () -> WorldgenConfig.parse("""
            {"schema_version": 1, "rules": [{"target": "tin", "min_y": 64, "max_y": 0}]}
            """, "bad-y"));
        assertThrows(PackValidationException.class, () -> WorldgenConfig.parse("""
            {"schema_version": 1, "rules": [{"target": "tin", "count_multiplier": -1.0}]}
            """, "bad-mult"));
        assertThrows(PackValidationException.class, () -> WorldgenConfig.parse("""
            {"schema_version": 1, "rules": [{"target": "INVALID TARGET"}]}
            """, "bad-target"));
        assertThrows(PackValidationException.class, () -> WorldgenConfig.parse("""
            {"schema_version": 1, "unknown_key": true}
            """, "bad-root"));

        Path missing = tempDir.resolve("worldgen.json");
        WorldgenConfig loaded = WorldgenConfig.load(missing, false, tempDir.resolve("diag.json"));
        assertTrue(loaded.isEmpty());
        assertFalse(Files.exists(tempDir.resolve("diag.json")));
    }

    @Test
    void multiplePerDimensionRulesCombineAllowedDimensionsInsteadOfMutuallyDisabling() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {
                  "target": "tin",
                  "dimensions": ["minecraft:overworld"],
                  "count_multiplier": 0.5
                },
                {
                  "target": "tin",
                  "dimensions": ["jamd:mining"],
                  "count_multiplier": 2.0
                }
              ]
            }
            """, "multi-dim");

        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));

        var overworld = cfg.resolve(tin, OVERWORLD, (id, tag) -> false);
        assertTrue(overworld.enabled());
        assertEquals(0.5, overworld.countMultiplier(), 1e-9);

        var mining = cfg.resolve(tin, MINING, (id, tag) -> false);
        assertTrue(mining.enabled());
        assertEquals(2.0, mining.countMultiplier(), 1e-9);

        var nether = cfg.resolve(tin, NETHER, (id, tag) -> false);
        assertFalse(nether.enabled());
    }

    @Test
    void narrowerWhitelistAndLaterUnconditionalEnableOverrideEarlierBroadWhitelist() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld", "minecraft:the_nether"]},
                {"target": "tin", "dimensions": ["minecraft:overworld"]},
                {"target": "uranium", "enabled": true}
              ]
            }
            """, "precedence");

        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        assertTrue(cfg.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(tin, NETHER, (id, tag) -> false).enabled());

        Set<Identifier> uranium = Set.of(Identifier.parse("resourceunified:uranium_ore"));
        assertTrue(cfg.resolve(uranium, MINING, (id, tag) -> false).enabled());
    }

    @Test
    void materialTargetDoesNotOvermatchCompoundThirdPartyOresAndClearsConflictingBounds() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "quartz", "enabled": false},
                {"target": "iron", "enabled": false},
                {"target": "*", "min_y": 0, "max_y": 64},
                {"target": "tin", "max_y": -16}
              ]
            }
            """, "compound");

        assertTrue(cfg.resolve(Set.of(Identifier.parse("ae2:certus_quartz_ore")), OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(cfg.resolve(Set.of(Identifier.parse("actuallyadditions:black_quartz_ore")), OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(cfg.resolve(Set.of(Identifier.parse("othermod:pig_iron_ore")), OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(Set.of(Identifier.parse("minecraft:nether_quartz_ore")), NETHER, (id, tag) -> false).enabled());

        var tin = cfg.resolve(Set.of(Identifier.parse("resourceunified:tin_ore")), OVERWORLD, (id, tag) -> false);
        assertTrue(tin.enabled());
        assertNull(tin.minY());
        assertEquals(-16, tin.maxY());
    }

    @Test
    void interleavedBroadAndSpecificDimensionWhitelistsDoNotPolluteEachOther() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "dimensions": ["minecraft:overworld"]},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "interleaved-whitelists");

        Set<Identifier> iron = Set.of(Identifier.parse("minecraft:iron_ore"));
        assertTrue(cfg.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(cfg.resolve(iron, MINING, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(iron, NETHER, (id, tag) -> false).enabled());

        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        assertTrue(cfg.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(tin, NETHER, (id, tag) -> false).enabled());
    }

    @Test
    void laterEnabledRuleResetsEarlierZeroMultiplierAndCustomMaterialPrefixDoesNotOvermatch() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "count_multiplier": 0.0},
                {"target": "tin", "enabled": true}
              ]
            }
            """, "reset-zero-mult");

        var tin = cfg.resolve(Set.of(Identifier.parse("resourceunified:tin_ore")), OVERWORLD, (id, tag) -> false);
        assertTrue(tin.enabled());
        assertEquals(1.0, tin.countMultiplier(), 1e-9);

        var iron = cfg.resolve(Set.of(Identifier.parse("minecraft:iron_ore")), OVERWORLD, (id, tag) -> false);
        assertFalse(iron.enabled());
        assertEquals(0.0, iron.countMultiplier(), 1e-9);

        WorldgenConfig customPrefix = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "enabled": false}
              ]
            }
            """, "custom-material-prefix");
        assertTrue(customPrefix.resolve(Set.of(Identifier.parse("resourceunified:tin_alloy_ore")), OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(customPrefix.resolve(Set.of(Identifier.parse("resourceunified:deepslate_tin_ore")), OVERWORLD, (id, tag) -> false).enabled());
    }

    @Test
    void interleavedSpecificUnconditionalEnableSurvivesLaterBroadWhitelist() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "enabled": true, "count_multiplier": 2.0},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "interleaved-unconditional-enable");

        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        var tinOverworld = cfg.resolve(tin, OVERWORLD, (id, tag) -> false);
        assertTrue(tinOverworld.enabled());
        assertEquals(2.0, tinOverworld.countMultiplier(), 1e-9);
        assertTrue(cfg.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertTrue(cfg.resolve(tin, NETHER, (id, tag) -> false).enabled());

        Set<Identifier> iron = Set.of(Identifier.parse("minecraft:iron_ore"));
        assertTrue(cfg.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(cfg.resolve(iron, MINING, (id, tag) -> false).enabled());
        assertFalse(cfg.resolve(iron, NETHER, (id, tag) -> false).enabled());
    }

    @Test
    void equalSpecificityDistinctTargetsUnionAllowedDimensionsInsteadOfMutualDisable() {
        WorldgenConfig cfg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "dimensions": ["minecraft:overworld"], "count_multiplier": 0.5},
                {"target": "#c:ores/tin", "dimensions": ["jamd:mining"], "count_multiplier": 2.0}
              ]
            }
            """, "equal-spec-union");

        var tinTag = TagKey.create(Registries.BLOCK, Identifier.parse("c:ores/tin"));
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));

        var overworld = cfg.resolve(tin, OVERWORLD, (id, tag) -> tag.equals(tinTag));
        assertTrue(overworld.enabled());
        assertEquals(0.5, overworld.countMultiplier(), 1e-9);

        var mining = cfg.resolve(tin, MINING, (id, tag) -> tag.equals(tinTag));
        assertTrue(mining.enabled());
        assertEquals(2.0, mining.countMultiplier(), 1e-9);

        var nether = cfg.resolve(tin, NETHER, (id, tag) -> tag.equals(tinTag));
        assertFalse(nether.enabled());
    }

    @Test
    void narrowerDisableAndZeroMultiplierSurviveLaterBroaderDimensionWhitelists() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        Set<Identifier> iron = Set.of(Identifier.parse("minecraft:iron_ore"));

        // 1. Interleaved narrower enabled:false between split * whitelists
        WorldgenConfig interleavedDisable = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "enabled": false},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "interleaved-disable");
        assertFalse(interleavedDisable.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(interleavedDisable.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(interleavedDisable.resolve(tin, NETHER, (id, tag) -> false).enabled());
        assertTrue(interleavedDisable.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(interleavedDisable.resolve(iron, MINING, (id, tag) -> false).enabled());
        assertFalse(interleavedDisable.resolve(iron, NETHER, (id, tag) -> false).enabled());

        // 2. Dimension-scoped broader tuning rule after narrower disable
        WorldgenConfig tuningAfterDisable = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "enabled": false},
                {"target": "*", "dimensions": ["minecraft:overworld"], "min_y": 0, "max_y": 64}
              ]
            }
            """, "tuning-after-disable");
        assertFalse(tuningAfterDisable.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());

        // 3. Narrower count_multiplier: 0.0 survives later broader whitelist
        WorldgenConfig zeroMult = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "count_multiplier": 0.0},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "zero-mult-survives");
        assertFalse(zeroMult.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(zeroMult.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertEquals(0.0, zeroMult.resolve(tin, MINING, (id, tag) -> false).countMultiplier(), 1e-9);
    }

    @Test
    void narrowerPerDimensionDisablesSurviveLaterBroaderWhitelists() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));

        // 1. Interleaved exclude_dimensions between split * whitelists
        WorldgenConfig interleavedExclude = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["jamd:mining"]},
                {"target": "tin", "exclude_dimensions": ["minecraft:overworld"]},
                {"target": "*", "dimensions": ["minecraft:overworld"]}
              ]
            }
            """, "interleaved-exclude");
        assertFalse(interleavedExclude.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(interleavedExclude.resolve(tin, MINING, (id, tag) -> false).enabled());

        // 2. Interleaved dimensions + enabled:false before broader whitelist
        WorldgenConfig dimDisable = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "dimensions": ["jamd:mining"], "enabled": false},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "dim-disable");
        assertTrue(dimDisable.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(dimDisable.resolve(tin, MINING, (id, tag) -> false).enabled());

        // 3. Single rule with both dimensions and exclude_dimensions before broader whitelist
        WorldgenConfig bothIncludeExclude = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "dimensions": ["minecraft:overworld", "jamd:mining"], "exclude_dimensions": ["minecraft:overworld"]},
                {"target": "*", "dimensions": ["minecraft:overworld"]}
              ]
            }
            """, "both-include-exclude");
        assertFalse(bothIncludeExclude.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(bothIncludeExclude.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(bothIncludeExclude.resolve(tin, NETHER, (id, tag) -> false).enabled());
    }

    @Test
    void narrowerEnablePreservesMonotonicityAndSurvivesLaterBroaderDisables() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        Set<Identifier> iron = Set.of(Identifier.parse("minecraft:iron_ore"));

        // 1. Monotonicity: adding {"target": "tin", "enabled": true} MUST NEVER disable tin
        WorldgenConfig mono = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "enabled": true},
                {"target": "*", "enabled": false},
                {"target": "*", "dimensions": ["minecraft:overworld"]}
              ]
            }
            """, "monotonicity");
        assertTrue(mono.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(mono.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(mono.resolve(iron, NETHER, (id, tag) -> false).enabled());

        // 2. Interleaved narrower enabled:true survives split broader negative rules
        WorldgenConfig splitNeg = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"], "enabled": false},
                {"target": "tin", "enabled": true},
                {"target": "*", "dimensions": ["jamd:mining"], "enabled": false}
              ]
            }
            """, "split-negative");
        assertTrue(splitNeg.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(splitNeg.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(splitNeg.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(splitNeg.resolve(iron, MINING, (id, tag) -> false).enabled());
    }

    @Test
    void dimensionScopedZeroCountMultiplierActsAsDisableNotPositiveWhitelist() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));

        // 1. dimensions + count_multiplier: 0.0 interleaved with split * whitelists disables only mining
        WorldgenConfig interleavedZero = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"]},
                {"target": "tin", "dimensions": ["jamd:mining"], "count_multiplier": 0.0},
                {"target": "*", "dimensions": ["jamd:mining"]}
              ]
            }
            """, "interleaved-dim-zero");
        assertTrue(interleavedZero.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(interleavedZero.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(interleavedZero.resolve(tin, NETHER, (id, tag) -> false).enabled());

        // 2. Standalone dimensions + count_multiplier: 0.0 disables only the targeted dimension
        WorldgenConfig standaloneDimZero = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "dimensions": ["jamd:mining"], "count_multiplier": 0.0}
              ]
            }
            """, "standalone-dim-zero");
        assertTrue(standaloneDimZero.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(standaloneDimZero.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertTrue(standaloneDimZero.resolve(tin, NETHER, (id, tag) -> false).enabled());

        // 3. exclude_dimensions + count_multiplier: 0.0 spares the excluded dimension
        WorldgenConfig excludeZero = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "exclude_dimensions": ["minecraft:overworld"], "count_multiplier": 0.0}
              ]
            }
            """, "exclude-dim-zero");
        assertTrue(excludeZero.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(excludeZero.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertFalse(excludeZero.resolve(tin, NETHER, (id, tag) -> false).enabled());
    }

    @Test
    void narrowerPositiveMultiplierSurvivesSplitZeroMultiplierRules() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));
        Set<Identifier> iron = Set.of(Identifier.parse("minecraft:iron_ore"));

        // 1. Split dimension-scoped count_multiplier: 0.0 with interleaved narrower positive multiplier
        WorldgenConfig splitZero = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"], "count_multiplier": 0.0},
                {"target": "tin", "count_multiplier": 2.0},
                {"target": "*", "dimensions": ["jamd:mining"], "count_multiplier": 0.0}
              ]
            }
            """, "split-zero-mult");
        assertTrue(splitZero.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertEquals(2.0, splitZero.resolve(tin, OVERWORLD, (id, tag) -> false).countMultiplier(), 1e-9);
        assertTrue(splitZero.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertEquals(2.0, splitZero.resolve(tin, MINING, (id, tag) -> false).countMultiplier(), 1e-9);
        assertFalse(splitZero.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
        assertFalse(splitZero.resolve(iron, MINING, (id, tag) -> false).enabled());

        // 2. Split exclude_dimensions + count_multiplier: 0.0 with interleaved narrower positive multiplier
        WorldgenConfig splitExclZero = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "exclude_dimensions": ["minecraft:overworld"], "count_multiplier": 0.0},
                {"target": "tin", "count_multiplier": 2.0},
                {"target": "*", "exclude_dimensions": ["jamd:mining"], "count_multiplier": 0.0}
              ]
            }
            """, "split-excl-zero");
        assertTrue(splitExclZero.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertTrue(splitExclZero.resolve(tin, MINING, (id, tag) -> false).enabled());
        assertTrue(splitExclZero.resolve(tin, NETHER, (id, tag) -> false).enabled());

        // 3. Narrower positive multiplier before broader zero multiplier
        WorldgenConfig inv = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "count_multiplier": 2.0},
                {"target": "*", "count_multiplier": 0.0}
              ]
            }
            """, "narrower-before-broad-zero");
        assertTrue(inv.resolve(tin, OVERWORLD, (id, tag) -> false).enabled());
        assertEquals(2.0, inv.resolve(tin, OVERWORLD, (id, tag) -> false).countMultiplier(), 1e-9);
        assertFalse(inv.resolve(iron, OVERWORLD, (id, tag) -> false).enabled());
    }

    @Test
    void narrowerTuningAndYBoundsAreNeverClobberedByLaterBroaderRules() {
        Set<Identifier> tin = Set.of(Identifier.parse("resourceunified:tin_ore"));

        // 1. Split positive * tuning with interleaved narrower tin tuning
        WorldgenConfig splitTuning = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"], "count_multiplier": 0.5, "min_y": -64, "max_y": 0},
                {"target": "tin", "enabled": true, "count_multiplier": 2.0, "min_y": 16, "max_y": 48},
                {"target": "*", "dimensions": ["jamd:mining"], "count_multiplier": 0.5, "min_y": -64, "max_y": 0}
              ]
            }
            """, "split-tuning");
        for (Identifier dim : new Identifier[]{OVERWORLD, MINING, NETHER}) {
            var res = splitTuning.resolve(tin, dim, (id, tag) -> false);
            assertTrue(res.enabled(), dim.toString());
            assertEquals(2.0, res.countMultiplier(), 1e-9, dim.toString());
            assertEquals(16, res.minY(), dim.toString());
            assertEquals(48, res.maxY(), dim.toString());
        }

        // 2. Narrower enabled+tuning followed by broader disabled+tuning keeps narrower tuning
        WorldgenConfig rejectedLeak = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "tin", "enabled": true, "count_multiplier": 2.0, "min_y": 16, "max_y": 48},
                {"target": "*", "enabled": false, "count_multiplier": 0.5, "min_y": -64, "max_y": 0}
              ]
            }
            """, "rejected-tuning-leak");
        var res2 = rejectedLeak.resolve(tin, OVERWORLD, (id, tag) -> false);
        assertTrue(res2.enabled());
        assertEquals(2.0, res2.countMultiplier(), 1e-9);
        assertEquals(16, res2.minY());
        assertEquals(48, res2.maxY());

        // 3. Split * Y-band with interleaved narrower single-bound max_y
        WorldgenConfig splitY = WorldgenConfig.parse("""
            {
              "schema_version": 1,
              "rules": [
                {"target": "*", "dimensions": ["minecraft:overworld"], "min_y": 0, "max_y": 64},
                {"target": "tin", "max_y": -16},
                {"target": "*", "dimensions": ["jamd:mining"], "min_y": 0, "max_y": 64}
              ]
            }
            """, "split-y-band");
        for (Identifier dim : new Identifier[]{OVERWORLD, MINING}) {
            var r = splitY.resolve(tin, dim, (id, tag) -> false);
            assertTrue(r.enabled(), dim.toString());
            assertNull(r.minY(), dim.toString());
            assertEquals(-16, r.maxY(), dim.toString());
        }
    }
}
