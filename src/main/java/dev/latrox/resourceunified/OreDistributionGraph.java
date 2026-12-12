package dev.latrox.resourceunified;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure analytical vertical distribution builder for ore generation viewer graphs.
 * Computes exact per-Y relative generation density across Minecraft height providers,
 * optional Overworld stone/deepslate host weighting, peak bands, snapped plot axes,
 * and compact 64-bin normalized curves.
 */
public final class OreDistributionGraph {
    public static final int BIN_COUNT = 64;
    private static final double EPSILON = 1e-12;

    public enum Shape {
        UNIFORM,
        TRAPEZOID,
        BIASED_TO_BOTTOM,
        VERY_BIASED_TO_BOTTOM,
        CONSTANT,
        SURFACE,
        SAMPLED
    }

    public enum HostLayer {
        ANY,
        OVERWORLD_STONE,
        OVERWORLD_DEEPSLATE
    }

    public record FeatureContribution(
        Shape shape,
        int minY,
        int maxY,
        int plateau,
        int inner,
        double weight,
        HostLayer hostLayer,
        double[] sampledPmf
    ) {
        public FeatureContribution {
            sampledPmf = sampledPmf == null ? null : sampledPmf.clone();
        }

        public FeatureContribution(Shape shape, int minY, int maxY, int plateau, int inner,
                                   double weight, HostLayer hostLayer) {
            this(shape, minY, maxY, plateau, inner, weight, hostLayer, null);
        }

        public static FeatureContribution sampled(int minY, double[] pmf, double weight, HostLayer hostLayer) {
            int len = pmf == null ? 0 : pmf.length;
            int maxY = len > 0 ? minY + len - 1 : minY;
            return new FeatureContribution(Shape.SAMPLED, minY, maxY, 0, 1, weight, hostLayer, pmf);
        }

        /** One-sided limits reject attempts. Keep the original peak and reduce this feature's
         * relative weight by the lost probability mass when combining it with other features. */
        FeatureContribution clipped(int lo, int hi) {
            lo = Math.max(lo, minY);
            hi = Math.min(hi, maxY);
            if (lo > hi) return sampled(lo, new double[0], 0, hostLayer);
            if (lo == minY && hi == maxY) return this;
            if (shape == Shape.SURFACE)
                return new FeatureContribution(shape, lo, hi, plateau, inner, weight, hostLayer);
            double[] original = shape == Shape.SAMPLED ? normalizedSampledPmf(sampledPmf)
                : heightPmf(shape, minY, maxY, plateau, inner);
            if (original.length == 0) return sampled(lo, new double[0], 0, hostLayer);
            double[] retained = Arrays.copyOfRange(original, lo - minY, hi - minY + 1);
            double remaining = Arrays.stream(retained).sum();
            return sampled(lo, retained, weight * remaining, hostLayer);
        }

        @Override
        public double[] sampledPmf() {
            return sampledPmf == null ? null : sampledPmf.clone();
        }
    }

    public record ComputedCurve(
        int effectiveMinY,
        int effectiveMaxY,
        int plotMinY,
        int plotMaxY,
        int peakMinY,
        int peakMaxY,
        byte[] densityBins
    ) {}

    private OreDistributionGraph() {}

    /** Computes the combined relative vertical density profile for an ore in one dimension. */
    public static ComputedCurve compute(List<FeatureContribution> contributions, int worldMinY, int worldMaxYExclusive) {
        int worldMaxInclusive = Math.max(worldMinY, worldMaxYExclusive - 1);
        int height = worldMaxInclusive - worldMinY + 1;
        if (contributions.isEmpty() || height <= 0) {
            return new ComputedCurve(worldMinY, worldMaxInclusive, worldMinY, worldMaxInclusive,
                worldMinY, worldMaxInclusive, new byte[0]);
        }

        double[] weighted = new double[height];
        double[] unweighted = new double[height];
        for (FeatureContribution c : contributions) {
            if (c.weight() <= 0.0) continue;
            if (c.shape() == Shape.SURFACE) {
                addSurfaceDistribution(weighted, unweighted, worldMinY, worldMaxInclusive, c);
                continue;
            }
            int lo = Math.min(c.minY(), c.maxY());
            int hi = Math.max(c.minY(), c.maxY());
            double[] pmf = c.shape() == Shape.SAMPLED
                ? normalizedSampledPmf(c.sampledPmf())
                : heightPmf(c.shape(), lo, hi, c.plateau(), c.inner());
            if (pmf.length == 0) continue;

            for (int k = 0; k < pmf.length; k++) {
                int y = lo + k;
                if (y < worldMinY || y > worldMaxInclusive) continue;
                double base = c.weight() * pmf[k];
                if (base <= 0.0) continue;
                weighted[y - worldMinY] += base * hostFactor(c.hostLayer(), y);
                unweighted[y - worldMinY] += base;
            }
        }

        // Only fall back to unweighted density if the entire combined ore has zero density
        // in its Overworld host rock (e.g. a pack explicitly overrides a stone ore into negative Y).
        // Never fall back per-contribution, so high-altitude mountain features that also list
        // deepslate_ore_replaceables cannot inject phantom peaks into deepslate ore graphs.
        double[] density = weighted;
        int effMin = Integer.MAX_VALUE;
        int effMax = Integer.MIN_VALUE;
        double maxDensity = 0.0;
        for (int i = 0; i < height; i++) {
            double d = density[i];
            if (d > EPSILON) {
                int y = worldMinY + i;
                if (y < effMin) effMin = y;
                if (y > effMax) effMax = y;
                if (d > maxDensity) maxDensity = d;
            }
        }
        if (effMin > effMax || maxDensity <= EPSILON) {
            density = unweighted;
            effMin = Integer.MAX_VALUE;
            effMax = Integer.MIN_VALUE;
            maxDensity = 0.0;
            for (int i = 0; i < height; i++) {
                double d = density[i];
                if (d > EPSILON) {
                    int y = worldMinY + i;
                    if (y < effMin) effMin = y;
                    if (y > effMax) effMax = y;
                    if (d > maxDensity) maxDensity = d;
                }
            }
        }
        if (effMin > effMax || maxDensity <= EPSILON) {
            return new ComputedCurve(worldMinY, worldMaxInclusive, worldMinY, worldMaxInclusive,
                worldMinY, worldMaxInclusive, new byte[0]);
        }

        // Identify the strongest contiguous peak band (>= 98.5% of maxDensity).
        double peakThreshold = maxDensity * 0.985;
        int bestStart = effMin;
        int bestEnd = effMin;
        double bestIntegral = -1.0;
        int curStart = Integer.MIN_VALUE;
        double curIntegral = 0.0;
        for (int y = effMin; y <= effMax; y++) {
            double d = density[y - worldMinY];
            if (d >= peakThreshold) {
                if (curStart == Integer.MIN_VALUE) {
                    curStart = y;
                    curIntegral = d;
                } else {
                    curIntegral += d;
                }
            } else if (curStart != Integer.MIN_VALUE) {
                if (curIntegral > bestIntegral) {
                    bestIntegral = curIntegral;
                    bestStart = curStart;
                    bestEnd = y - 1;
                }
                curStart = Integer.MIN_VALUE;
                curIntegral = 0.0;
            }
        }
        if (curStart != Integer.MIN_VALUE && curIntegral > bestIntegral) {
            bestStart = curStart;
            bestEnd = effMax;
        }

        int[] plotBounds = snapPlotRange(effMin, effMax, worldMinY, worldMaxYExclusive);
        int plotMinY = plotBounds[0];
        int plotMaxY = plotBounds[1];
        byte[] bins = sampleBins(density, worldMinY, worldMaxInclusive, plotMinY, plotMaxY, maxDensity);
        return new ComputedCurve(effMin, effMax, plotMinY, plotMaxY, bestStart, bestEnd, bins);
    }

    static double[] heightPmf(Shape shape, int lo, int hi, int plateau, int inner) {
        int span = hi - lo;
        if (span < 0) return new double[0];
        int range = span + 1;
        double[] pmf = new double[range];
        switch (shape) {
            case CONSTANT -> pmf[0] = 1.0;
            case UNIFORM, SURFACE, SAMPLED -> Arrays.fill(pmf, 1.0 / range);
            case TRAPEZOID -> {
                int p = Math.max(0, Math.min(plateau, span));
                if (p >= span) {
                    Arrays.fill(pmf, 1.0 / range);
                    break;
                }
                int slope = (span - p) / 2;
                int midSpan = span - slope;
                int a = Math.min(midSpan, slope);
                int b = Math.max(midSpan, slope);
                double denom = (double) (a + 1) * (b + 1);
                for (int k = 0; k < range; k++) {
                    int ways;
                    if (k < a) {
                        ways = k + 1;
                    } else if (k <= b) {
                        ways = a + 1;
                    } else {
                        ways = span - k + 1;
                    }
                    pmf[k] = ways / denom;
                }
            }
            case BIASED_TO_BOTTOM -> {
                int clampedInner = Math.max(1, Math.min(inner, range));
                int outerCount = range - clampedInner + 1;
                double running = 0.0;
                for (int k = range - 1; k >= 0; k--) {
                    int r = k + 1;
                    if (r >= clampedInner) {
                        running += 1.0 / (outerCount * (double) r);
                    }
                    pmf[k] = running;
                }
            }
            case VERY_BIASED_TO_BOTTOM -> {
                int clampedInner = Math.max(1, Math.min(inner, range));
                int outerCount = range - clampedInner + 1;
                // Two-stage bottom bias: r1 uniform in [clampedInner..range], r2 uniform in [1..r1], k uniform in [0..r2-1].
                double[] r2Prob = new double[range + 1];
                double suffixR1 = 0.0;
                for (int r2 = range; r2 >= 1; r2--) {
                    if (r2 >= clampedInner) {
                        suffixR1 += 1.0 / (outerCount * (double) r2);
                    }
                    r2Prob[r2] = suffixR1;
                }
                double suffixR2 = 0.0;
                for (int k = range - 1; k >= 0; k--) {
                    int r2 = k + 1;
                    suffixR2 += r2Prob[r2] / r2;
                    pmf[k] = suffixR2;
                }
            }
        }
        return pmf;
    }

    private static double[] normalizedSampledPmf(double[] raw) {
        if (raw == null || raw.length == 0) return new double[0];
        double sum = 0.0;
        for (double v : raw) {
            if (v > 0.0) sum += v;
        }
        if (sum <= EPSILON) return new double[0];
        double[] out = new double[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = raw[i] > 0.0 ? raw[i] / sum : 0.0;
        }
        return out;
    }

    /** Clamps a sampled PMF starting at {@code baseMinY} to {@code [clampMinY, clampMaxY]} and renormalizes. */
    public static double[] sliceSampledPmf(int baseMinY, double[] basePmf, int clampMinY, int clampMaxY) {
        if (basePmf == null || basePmf.length == 0 || clampMinY > clampMaxY) return new double[0];
        int baseMaxY = baseMinY + basePmf.length - 1;
        int lo = Math.max(baseMinY, clampMinY);
        int hi = Math.min(baseMaxY, clampMaxY);
        if (lo > hi) return new double[0];
        double[] sliced = new double[hi - lo + 1];
        double sum = 0.0;
        for (int y = lo; y <= hi; y++) {
            double v = basePmf[y - baseMinY];
            if (v > 0.0) {
                sliced[y - lo] = v;
                sum += v;
            }
        }
        if (sum <= EPSILON) return new double[0];
        for (int i = 0; i < sliced.length; i++) {
            sliced[i] /= sum;
        }
        return sliced;
    }

    /** Applies one boundary-preserving 3-tap binomial smooth (exact on uniform & linear slopes) and normalizes. */
    public static double[] smoothSampledPmf(double[] raw) {
        double[] norm = normalizedSampledPmf(raw);
        if (norm.length < 5) return norm;
        double[] out = new double[norm.length];
        out[0] = 0.75 * norm[0] + 0.25 * norm[1];
        for (int i = 1; i < norm.length - 1; i++) {
            out[i] = 0.25 * norm[i - 1] + 0.50 * norm[i] + 0.25 * norm[i + 1];
        }
        out[norm.length - 1] = 0.25 * norm[norm.length - 2] + 0.75 * norm[norm.length - 1];
        return normalizedSampledPmf(out);
    }

    /** Classifies a normalized sampled PMF into a concise display shape label. */
    public static String classifySampledShape(int minY, double[] pmf) {
        if (pmf == null || pmf.length <= 1) return "constant";
        double maxP = 0.0;
        int peakIdx = 0;
        for (int i = 0; i < pmf.length; i++) {
            if (pmf[i] > maxP) {
                maxP = pmf[i];
                peakIdx = i;
            }
        }
        double meanP = 1.0 / pmf.length;
        if (maxP <= meanP * 1.30) {
            return "uniform";
        }
        if (peakIdx <= Math.max(1, pmf.length / 8) && pmf[0] >= maxP * 0.75) {
            return "biased";
        }
        return "trapezoid";
    }

    private static void addSurfaceDistribution(double[] weighted, double[] unweighted,
                                               int worldMinY, int worldMaxInclusive,
                                               FeatureContribution contribution) {
        // Approximate Overworld surface terrain / riverbed heights around sea level (Y 62..68).
        int center = Math.max(worldMinY, Math.min(worldMaxInclusive, 64));
        int lo = Math.max(worldMinY, center - 10);
        int hi = Math.min(worldMaxInclusive, center + 16);
        double sum = 0.0;
        double[] raw = new double[hi - lo + 1];
        for (int y = lo; y <= hi; y++) {
            double dist = (y - center) / 6.0;
            double v = Math.exp(-0.5 * dist * dist);
            raw[y - lo] = v;
            sum += v;
        }
        if (sum <= EPSILON) return;
        for (int y = Math.max(lo, contribution.minY()); y <= Math.min(hi, contribution.maxY()); y++) {
            double base = contribution.weight() * (raw[y - lo] / sum);
            weighted[y - worldMinY] += base * hostFactor(contribution.hostLayer(), y);
            unweighted[y - worldMinY] += base;
        }
    }

    /** Overworld stone vs deepslate host rock transition across Y 0..7. */
    static double hostFactor(HostLayer hostLayer, int y) {
        return switch (hostLayer) {
            case ANY -> 1.0;
            case OVERWORLD_STONE -> {
                if (y >= 8) yield 1.0;
                if (y < 0) yield 0.0;
                yield (y + 0.5) / 8.0;
            }
            case OVERWORLD_DEEPSLATE -> {
                if (y < 0) yield 1.0;
                if (y >= 8) yield 0.0;
                yield (7.5 - y) / 8.0;
            }
        };
    }

    static int[] snapPlotRange(int effMin, int effMax, int worldMinY, int worldMaxYExclusive) {
        int span = Math.max(0, effMax - effMin);
        int step;
        if (span <= 144) {
            step = 16;
        } else if (span <= 256) {
            step = 32;
        } else {
            step = 64;
        }
        int plotMin = Math.floorDiv(effMin, step) * step;
        int plotMax = Math.floorDiv(effMax + step - 1, step) * step;
        if (plotMax - plotMin < 16) {
            int center = (effMin + effMax) / 2;
            plotMin = Math.floorDiv(center - 8, 8) * 8;
            plotMax = plotMin + 16;
        }
        plotMin = Math.max(worldMinY, plotMin);
        plotMax = Math.min(worldMaxYExclusive, plotMax);
        if (plotMax <= plotMin) {
            plotMin = Math.max(worldMinY, effMin - 8);
            plotMax = Math.min(worldMaxYExclusive, effMax + 8);
            if (plotMax <= plotMin) {
                plotMax = plotMin + 1;
            }
        }
        return new int[] { plotMin, plotMax };
    }

    private static byte[] sampleBins(double[] density, int worldMinY, int worldMaxInclusive,
                                     int plotMinY, int plotMaxY, double maxDensity) {
        byte[] bins = new byte[BIN_COUNT];
        double span = plotMaxY - plotMinY;
        if (span <= 0.0 || maxDensity <= EPSILON) {
            return bins;
        }
        double binWidth = span / BIN_COUNT;
        for (int b = 0; b < BIN_COUNT; b++) {
            double yStart = plotMinY + b * binWidth;
            double yEnd = plotMinY + (b + 1) * binWidth;
            double value;
            if (binWidth >= 1.0) {
                // Area-weighted average over all integer Y layers intersecting [yStart, yEnd].
                int iStart = (int) Math.floor(yStart);
                int iEnd = (int) Math.floor(yEnd - 1e-9);
                double weighted = 0.0;
                double covered = 0.0;
                for (int y = iStart; y <= iEnd; y++) {
                    double overlap = Math.min(yEnd, y + 1.0) - Math.max(yStart, (double) y);
                    if (overlap <= 0.0) continue;
                    double d = (y >= worldMinY && y <= worldMaxInclusive) ? density[y - worldMinY] : 0.0;
                    weighted += d * overlap;
                    covered += overlap;
                }
                value = covered > 0.0 ? weighted / covered : 0.0;
            } else {
                // Narrow plot: sample linearly interpolated density at bin center.
                double yCenter = 0.5 * (yStart + yEnd);
                int yLo = (int) Math.floor(yCenter);
                int yHi = yLo + 1;
                double t = yCenter - yLo;
                double dLo = (yLo >= worldMinY && yLo <= worldMaxInclusive) ? density[yLo - worldMinY] : 0.0;
                double dHi = (yHi >= worldMinY && yHi <= worldMaxInclusive) ? density[yHi - worldMinY] : 0.0;
                value = dLo * (1.0 - t) + dHi * t;
            }
            double norm = Math.max(0.0, Math.min(1.0, value / maxDensity));
            int quantized = (int) Math.round(norm * 255.0);
            if (value > EPSILON && quantized == 0) {
                quantized = 1;
            }
            bins[b] = (byte) Math.min(255, quantized);
        }
        return bins;
    }

    /** Linearly interpolates normalized density (0..1) at fractional position {@code t} in [0..1]. */
    public static double sampleNormalized(byte[] bins, double t) {
        if (bins == null || bins.length == 0) return 0.0;
        if (bins.length == 1) return (bins[0] & 0xFF) / 255.0;
        double clamped = Math.max(0.0, Math.min(1.0, t));
        double scaled = clamped * (bins.length - 1);
        int i0 = (int) Math.floor(scaled);
        int i1 = Math.min(bins.length - 1, i0 + 1);
        double frac = scaled - i0;
        double v0 = (bins[i0] & 0xFF) / 255.0;
        double v1 = (bins[i1] & 0xFF) / 255.0;
        return v0 * (1.0 - frac) + v1 * frac;
    }

    /** Chooses 3..6 clean round Y-level ticks spanning {@code [plotMinY, plotMaxY]}. */
    public static List<Integer> computeAxisTicks(int plotMinY, int plotMaxY) {
        int span = plotMaxY - plotMinY;
        if (span <= 0) return List.of(plotMinY);
        int[] candidates = { 8, 16, 32, 64, 128 };
        int step = 64;
        for (int s : candidates) {
            if (span / (double) s <= 5.5) {
                step = s;
                break;
            }
        }
        List<Integer> ticks = new ArrayList<>();
        ticks.add(plotMinY);
        int first = Math.floorDiv(plotMinY, step) * step;
        if (first <= plotMinY) first += step;
        for (int y = first; y < plotMaxY; y += step) {
            if (y - plotMinY >= step / 2 && plotMaxY - y >= step / 2) {
                ticks.add(y);
            }
        }
        ticks.add(plotMaxY);
        return ticks;
    }
}
