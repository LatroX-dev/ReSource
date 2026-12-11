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
        SURFACE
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
        HostLayer hostLayer
    ) {}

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

        double[] density = new double[height];
        for (FeatureContribution c : contributions) {
            if (c.weight() <= 0.0) continue;
            if (c.shape() == Shape.SURFACE) {
                addSurfaceDistribution(density, worldMinY, worldMaxInclusive, c.weight());
                continue;
            }
            int lo = Math.min(c.minY(), c.maxY());
            int hi = Math.max(c.minY(), c.maxY());
            double[] pmf = heightPmf(c.shape(), lo, hi, c.plateau(), c.inner());
            if (pmf.length == 0) continue;

            // Check whether Overworld stone/deepslate host weighting leaves any positive density.
            // If a pack explicitly forces a stone ore into negative Y (or vice versa), fall back to unweighted.
            boolean applyHost = false;
            if (c.hostLayer() != HostLayer.ANY) {
                double weightedTotal = 0.0;
                for (int k = 0; k < pmf.length; k++) {
                    int y = lo + k;
                    if (y < worldMinY || y > worldMaxInclusive) continue;
                    weightedTotal += pmf[k] * hostFactor(c.hostLayer(), y);
                }
                applyHost = weightedTotal > EPSILON;
            }

            for (int k = 0; k < pmf.length; k++) {
                int y = lo + k;
                if (y < worldMinY || y > worldMaxInclusive) continue;
                double factor = applyHost ? hostFactor(c.hostLayer(), y) : 1.0;
                density[y - worldMinY] += c.weight() * pmf[k] * factor;
            }
        }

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
            case UNIFORM, SURFACE -> Arrays.fill(pmf, 1.0 / range);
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

    private static void addSurfaceDistribution(double[] density, int worldMinY, int worldMaxInclusive, double weight) {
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
        for (int y = lo; y <= hi; y++) {
            density[y - worldMinY] += weight * (raw[y - lo] / sum);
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
