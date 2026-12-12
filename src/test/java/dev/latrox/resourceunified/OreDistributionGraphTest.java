package dev.latrox.resourceunified;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OreDistributionGraphTest {
    @Test
    void oneSidedLimitsKeepNativePeakAndRetainOnlySurvivingWeight() {
        var original = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, 0, 100, 0, 1, 2.0, OreDistributionGraph.HostLayer.ANY);
        var lower = original.clipped(60, 100);
        var upper = original.clipped(0, 40);
        var lowerCurve = OreDistributionGraph.compute(List.of(lower), -64, 320);
        var upperCurve = OreDistributionGraph.compute(List.of(upper), -64, 320);
        assertEquals(60, lowerCurve.peakMinY());
        assertEquals(40, upperCurve.peakMaxY());
        assertEquals(2.0 * 41 * 42 / (2 * 51 * 51), lower.weight(), 1e-10);
        assertEquals(lower.weight(), upper.weight(), 1e-10);
        assertEquals(0, original.clipped(101, 140).weight());
        var sampled = OreDistributionGraph.FeatureContribution.sampled(
            20, new double[] { 0.1, 0.3, 0.6 }, 2.0, OreDistributionGraph.HostLayer.ANY);
        assertEquals(0.8, sampled.clipped(20, 21).weight(), 1e-10);
    }

    @Test
    void topConstantAndClippedSurfaceStayVisibleAtCorrectHeights() {
        var constant = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.CONSTANT, 319, 319, 0, 1, 1, OreDistributionGraph.HostLayer.ANY);
        var curve = OreDistributionGraph.compute(List.of(constant), -64, 320);
        assertEquals(319, curve.effectiveMinY());
        assertEquals(319, curve.effectiveMaxY());
        assertEquals(319, curve.peakMaxY());
        assertEquals(64, curve.densityBins().length);
        var surface = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.SURFACE, -64, 319, 0, 1, 1, OreDistributionGraph.HostLayer.ANY);
        var clamped = OreDistributionGraph.compute(List.of(surface.clipped(71, 319)), -64, 320);
        assertEquals(71, clamped.effectiveMinY());
        assertEquals(71, clamped.peakMinY());
    }

    @Test
    void trapezoidHeightPmfIsSymmetricSumsToOneAndMatchesPlateau() {
        double[] triangle = OreDistributionGraph.heightPmf(
            OreDistributionGraph.Shape.TRAPEZOID, -32, 32, 0, 1);
        assertEquals(65, triangle.length);
        double sum = 0.0;
        for (double v : triangle) sum += v;
        assertEquals(1.0, sum, 1e-9);
        assertEquals(triangle[0], triangle[64], 1e-12);
        // Peak at index 32 (Y = 0)
        for (int i = 0; i < triangle.length; i++) {
            assertTrue(triangle[32] >= triangle[i] - 1e-12);
        }

        double[] flatTop = OreDistributionGraph.heightPmf(
            OreDistributionGraph.Shape.TRAPEZOID, -32, 32, 16, 1);
        double flatSum = 0.0;
        for (double v : flatTop) flatSum += v;
        assertEquals(1.0, flatSum, 1e-9);
        // Flat plateau spanning [-8..+8] (indices 24..40)
        for (int i = 24; i <= 40; i++) {
            assertEquals(flatTop[32], flatTop[i], 1e-12);
        }
        assertTrue(flatTop[23] < flatTop[24]);
        assertTrue(flatTop[41] < flatTop[40]);
    }

    @Test
    void biasedAndVeryBiasedConcentrateAtBottomAndSumToOne() {
        double[] biased = OreDistributionGraph.heightPmf(
            OreDistributionGraph.Shape.BIASED_TO_BOTTOM, -64, 16, 0, 1);
        double[] veryBiased = OreDistributionGraph.heightPmf(
            OreDistributionGraph.Shape.VERY_BIASED_TO_BOTTOM, -64, 16, 0, 1);
        double sumB = 0.0, sumVB = 0.0;
        for (int i = 0; i < biased.length; i++) {
            sumB += biased[i];
            sumVB += veryBiased[i];
            if (i > 0) {
                assertTrue(biased[i - 1] >= biased[i] - 1e-12);
                assertTrue(veryBiased[i - 1] >= veryBiased[i] - 1e-12);
            }
        }
        assertEquals(1.0, sumB, 1e-9);
        assertEquals(1.0, sumVB, 1e-9);
        assertTrue(veryBiased[0] > biased[0], "very_biased_to_bottom should peak harder at minY than biased_to_bottom");
    }

    @Test
    void overworldStoneAndDeepslateHostWeightingSplitsSharedFeatureCleanly() {
        var stoneFeature = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, -32, 112, 0, 1, 80.0, OreDistributionGraph.HostLayer.OVERWORLD_STONE);
        var deepFeature = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, -32, 112, 0, 1, 80.0, OreDistributionGraph.HostLayer.OVERWORLD_DEEPSLATE);

        var stoneCurve = OreDistributionGraph.compute(List.of(stoneFeature), -64, 320);
        var deepCurve = OreDistributionGraph.compute(List.of(deepFeature), -64, 320);

        assertEquals(0, stoneCurve.effectiveMinY());
        assertEquals(112, stoneCurve.effectiveMaxY());
        assertTrue(stoneCurve.peakMinY() >= 36 && stoneCurve.peakMaxY() <= 44,
            "Stone tin peak should stay near trapezoid center Y=40, got " + stoneCurve.peakMinY() + ".." + stoneCurve.peakMaxY());
        assertEquals(OreDistributionGraph.BIN_COUNT, stoneCurve.densityBins().length);

        assertEquals(-32, deepCurve.effectiveMinY());
        assertEquals(7, deepCurve.effectiveMaxY());
        assertTrue(deepCurve.peakMinY() >= -4 && deepCurve.peakMaxY() <= 2,
            "Deepslate tin peak should sit right near Y=0 boundary, got " + deepCurve.peakMinY() + ".." + deepCurve.peakMaxY());
        assertEquals(OreDistributionGraph.BIN_COUNT, deepCurve.densityBins().length);

        // Fallback when a custom override forces a stone ore entirely into negative Y: still produces a non-empty curve.
        var forcedNegativeStone = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.UNIFORM, -48, -16, 0, 1, 40.0, OreDistributionGraph.HostLayer.OVERWORLD_STONE);
        var fallbackCurve = OreDistributionGraph.compute(List.of(forcedNegativeStone), -64, 320);
        assertEquals(-48, fallbackCurve.effectiveMinY());
        assertEquals(-16, fallbackCurve.effectiveMaxY());
        assertEquals(OreDistributionGraph.BIN_COUNT, fallbackCurve.densityBins().length);
        assertTrue(OreDistributionGraph.sampleNormalized(fallbackCurve.densityBins(), 0.5) > 0.9);
    }

    @Test
    void hostFallbackIsWholeOreNeverPerContributionSoMountainVeinsCannotPolluteDeepslate() {
        // Real multi-mod scenario: a deepslate ore has one genuine deep vein (-64..16) plus
        // two high-altitude stone/mountain veins (25..80 and 80..318) that happen to include
        // a deepslate_ore_replaceables target in their OreConfiguration.
        var deepVein = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.UNIFORM, -64, 16, 0, 1, 20.0, OreDistributionGraph.HostLayer.OVERWORLD_DEEPSLATE);
        var upperStoneVein = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, 25, 80, 0, 1, 150.0, OreDistributionGraph.HostLayer.OVERWORLD_DEEPSLATE);
        var mountainVein = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, 80, 318, 0, 1, 300.0, OreDistributionGraph.HostLayer.OVERWORLD_DEEPSLATE);

        var deepCurve = OreDistributionGraph.compute(List.of(deepVein, upperStoneVein, mountainVein), -64, 320);
        assertEquals(-64, deepCurve.effectiveMinY());
        assertEquals(7, deepCurve.effectiveMaxY(), "Mountain veins above Y=7 must never leak into deepslate curves");
        assertTrue(deepCurve.peakMaxY() <= 7, "Peak must remain inside deepslate band, got " + deepCurve.peakMaxY());
        assertTrue(deepCurve.plotMaxY() <= 16, "Plot axis should stay focused on deepslate, got " + deepCurve.plotMaxY());

        // Symmetric check for stone ore with a real upper vein and a deep-only vein (-64..-48).
        var shallowStone = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, -16, 48, 0, 1, 30.0, OreDistributionGraph.HostLayer.OVERWORLD_STONE);
        var deepOnly = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.UNIFORM, -64, -48, 0, 1, 200.0, OreDistributionGraph.HostLayer.OVERWORLD_STONE);

        var stoneCurve = OreDistributionGraph.compute(List.of(shallowStone, deepOnly), -64, 320);
        assertEquals(0, stoneCurve.effectiveMinY(), "Deep-only veins below Y=0 must never leak into stone curves");
        assertEquals(48, stoneCurve.effectiveMaxY());
        assertTrue(stoneCurve.peakMinY() >= 0);
    }

    @Test
    void sampledPmfSmoothsClampsClassifiesAndComputesAccurateCurve() {
        double[] rawTriangle = OreDistributionGraph.heightPmf(
            OreDistributionGraph.Shape.TRAPEZOID, -32, 60, 0, 1);
        double[] smoothed = OreDistributionGraph.smoothSampledPmf(rawTriangle);
        assertEquals(rawTriangle.length, smoothed.length);
        assertEquals("trapezoid", OreDistributionGraph.classifySampledShape(-32, smoothed));

        // Clamp to Y >= 0 and verify renormalization and peak preservation.
        double[] clamped = OreDistributionGraph.sliceSampledPmf(-32, smoothed, 0, 60);
        assertEquals(61, clamped.length);
        double sum = 0.0;
        for (double v : clamped) sum += v;
        assertEquals(1.0, sum, 1e-9);

        var sampledContribution = OreDistributionGraph.FeatureContribution.sampled(
            0, clamped, 50.0, OreDistributionGraph.HostLayer.OVERWORLD_STONE);
        var curve = OreDistributionGraph.compute(List.of(sampledContribution), -64, 320);
        assertEquals(0, curve.effectiveMinY());
        assertEquals(60, curve.effectiveMaxY());
        assertTrue(curve.peakMinY() >= 10 && curve.peakMaxY() <= 20,
            "Sampled triangle peak should stay around Y=14, got " + curve.peakMinY() + ".." + curve.peakMaxY());

        double[] uniform = OreDistributionGraph.heightPmf(OreDistributionGraph.Shape.UNIFORM, -64, 0, 0, 1);
        assertEquals("uniform", OreDistributionGraph.classifySampledShape(-64, OreDistributionGraph.smoothSampledPmf(uniform)));
        assertEquals("constant", OreDistributionGraph.classifySampledShape(12, new double[] { 1.0 }));
    }

    @Test
    void multiVeinCombinationCapturesDominantPeakAndFullSpan() {
        var mainVein = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.TRAPEZOID, -16, 80, 0, 1, 120.0, OreDistributionGraph.HostLayer.ANY);
        var deepVein = new OreDistributionGraph.FeatureContribution(
            OreDistributionGraph.Shape.UNIFORM, -64, -16, 0, 1, 20.0, OreDistributionGraph.HostLayer.ANY);

        var curve = OreDistributionGraph.compute(List.of(mainVein, deepVein), -64, 320);
        assertEquals(-64, curve.effectiveMinY());
        assertEquals(80, curve.effectiveMaxY());
        assertTrue(curve.peakMinY() >= 28 && curve.peakMaxY() <= 36);
        assertTrue(curve.plotMinY() <= -64 && curve.plotMaxY() >= 80);

        // Density near deep vein (-48) is positive but well below the dominant peak near +32.
        double tDeep = (-48.0 - curve.plotMinY()) / (curve.plotMaxY() - curve.plotMinY());
        double tPeak = (32.0 - curve.plotMinY()) / (curve.plotMaxY() - curve.plotMinY());
        double deepNorm = OreDistributionGraph.sampleNormalized(curve.densityBins(), tDeep);
        double peakNorm = OreDistributionGraph.sampleNormalized(curve.densityBins(), tPeak);
        assertTrue(deepNorm > 0.05 && deepNorm < 0.6, "deepNorm=" + deepNorm);
        assertTrue(peakNorm > 0.9, "peakNorm=" + peakNorm);
    }

    @Test
    void axisTicksStayCompactOrderedAndBounded() {
        List<Integer> ticks = OreDistributionGraph.computeAxisTicks(-64, 128);
        assertEquals(-64, ticks.getFirst());
        assertEquals(128, ticks.getLast());
        assertTrue(ticks.size() >= 3 && ticks.size() <= 7, "ticks=" + ticks);
        assertTrue(ticks.contains(0), "Expected 0 tick in [-64..128]: " + ticks);
        for (int i = 1; i < ticks.size(); i++) {
            assertTrue(ticks.get(i) > ticks.get(i - 1));
        }
    }

    @Test
    void oreGenEntryUsesValueEqualityForDensityBinsAndRoundTripsViaStreamCodec() {
        byte[] bins1 = new byte[OreDistributionGraph.BIN_COUNT];
        byte[] bins2 = new byte[OreDistributionGraph.BIN_COUNT];
        for (int i = 0; i < bins1.length; i++) {
            bins1[i] = (byte) (i * 4);
            bins2[i] = (byte) (i * 4);
        }
        var entryA = new NativeOrePlacements.OreGenEntry(
            Identifier.parse("resourceunified:tin_ore"),
            Identifier.parse("resourceunified:raw_tin"),
            Identifier.parse("minecraft:overworld"),
            0, 112, "trapezoid", "1 feature · Y 0..112",
            0, 112, 38, 42, bins1);
        var entryB = new NativeOrePlacements.OreGenEntry(
            Identifier.parse("resourceunified:tin_ore"),
            Identifier.parse("resourceunified:raw_tin"),
            Identifier.parse("minecraft:overworld"),
            0, 112, "trapezoid", "1 feature · Y 0..112",
            0, 112, 38, 42, bins2);

        // Mutating caller's input array must not mutate entryA.
        bins1[10] = 0;
        assertEquals(entryA, entryB);
        assertEquals(entryA.hashCode(), entryB.hashCode());
        Set<NativeOrePlacements.OreGenEntry> set = new HashSet<>();
        set.add(entryA);
        assertTrue(set.contains(entryB));

        // Verify Netty StreamCodec roundtrip.
        ByteBuf buf = Unpooled.buffer();
        try {
            OreAvailability.encodeOreGenEntry(buf, entryA);
            NativeOrePlacements.OreGenEntry decoded = OreAvailability.decodeOreGenEntry(buf);
            assertEquals(entryA, decoded);
            assertArrayEquals(entryA.densityBins(), decoded.densityBins());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }
}
