package dev.latrox.resourceunified.client;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.OreDistributionGraph;
import dev.latrox.resourceunified.pack.MaterialFamilies;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Shared client renderer for the interactive Ore Generation distribution graph in EMI and JEI.
 */
public final class OreGenerationGraphRenderer {
    public static final int PANEL_WIDTH = 180;
    public static final int PANEL_HEIGHT = 92;

    /** Y offset where the graph area begins (below the item slots and header). */
    public static final int GRAPH_SECTION_Y = 25;

    private static final int BOX_X = 4;
    private static final int BOX_Y_LOCAL = 1; // absolute y = 26
    private static final int BOX_W = 172;
    private static final int BOX_H = 51;      // absolute y = 26..77

    private static final int PLOT_X = BOX_X + 3;          // 7
    private static final int PLOT_Y_LOCAL = BOX_Y_LOCAL + 4; // 5 (abs 30)
    private static final int PLOT_W = BOX_W - 6;          // 166
    private static final int PLOT_H = BOX_H - 7;          // 44
    private static final int PLOT_BOTTOM_LOCAL = PLOT_Y_LOCAL + PLOT_H; // 49 (abs 74)
    private static final int AXIS_LABEL_Y_LOCAL = BOX_Y_LOCAL + BOX_H + 3; // 55 (abs 80)

    private static final Identifier OVERWORLD = Identifier.withDefaultNamespace("overworld");

    private static final Map<String, Integer> ORE_ACCENTS = Map.ofEntries(
        Map.entry("aluminum", 0xCFDCE8),
        Map.entry("boron", 0xA8B5C4),
        Map.entry("californium", 0xE678E2),
        Map.entry("chromium", 0xC6B8DC),
        Map.entry("cinnabar", 0xEB5757),
        Map.entry("coal", 0x8E97A4),
        Map.entry("copper", 0xE88754),
        Map.entry("desh", 0xE29A5A),
        Map.entry("diamond", 0x5EEAE0),
        Map.entry("dimensional_shard", 0x7AE6E2),
        Map.entry("emerald", 0x48DE78),
        Map.entry("fluorite", 0x70DEE8),
        Map.entry("gold", 0xF5CE44),
        Map.entry("infinity", 0x8474F5),
        Map.entry("iridium", 0xD6C4FF),
        Map.entry("iron", 0xDFC1A4),
        Map.entry("lapis", 0x5282F0),
        Map.entry("lead", 0x848EC4),
        Map.entry("naquadah", 0x54DC8C),
        Map.entry("nickel", 0xDDD19B),
        Map.entry("novite", 0x70DAB8),
        Map.entry("osmium", 0x8CCAF0),
        Map.entry("peridot", 0x78D85A),
        Map.entry("platinum", 0x9AEAF4),
        Map.entry("prosperity", 0x98E2DA),
        Map.entry("quartz", 0xEDE5DA),
        Map.entry("redstone", 0xEB4848),
        Map.entry("ruby", 0xEB4A68),
        Map.entry("salt", 0xE4E8F0),
        Map.entry("sapphire", 0x5490F6),
        Map.entry("silver", 0xD8E6F4),
        Map.entry("soulium", 0xB88262),
        Map.entry("sulfur", 0xEED84A),
        Map.entry("tin", 0xA8C6DC),
        Map.entry("titanium", 0xB8CDE2),
        Map.entry("uranium", 0x7EE25C),
        Map.entry("zinc", 0x9AD6BA)
    );

    private OreGenerationGraphRenderer() {}

    /** Renders the complete recipe panel (header + graph) in recipe-local coordinates (used by JEI). */
    public static void renderFull(GuiGraphicsExtractor graphics, NativeOrePlacements.OreGenEntry entry,
                                  boolean hasDropSlot, int mouseX, int mouseY) {
        int textX = hasDropSlot ? 48 : 26;
        int headerWidth = PANEL_WIDTH - textX;
        graphics.pose().pushMatrix();
        graphics.pose().translate(textX, 0);
        renderHeaderLocal(graphics, entry, headerWidth);
        graphics.pose().popMatrix();

        graphics.pose().pushMatrix();
        graphics.pose().translate(0, GRAPH_SECTION_Y);
        renderGraphLocal(graphics, entry, mouseX, mouseY - GRAPH_SECTION_Y);
        graphics.pose().popMatrix();
    }

    /** Renders the header text in a region starting at x = textX, y = 0 (used by EMI and JEI). */
    public static void renderHeaderLocal(GuiGraphicsExtractor graphics, NativeOrePlacements.OreGenEntry entry,
                                         int availableWidth) {
        Font font = Minecraft.getInstance().font;
        if (font == null) return;
        int maxW = Math.max(20, availableWidth - 4);
        String dimLabel = formatDimension(entry.dimension());
        String peakBadge = compactPeakBadge(entry);

        int badgeW = font.width(peakBadge);
        if (!peakBadge.isEmpty() && badgeW + 24 < maxW) {
            int dimMax = maxW - badgeW - 6;
            graphics.text(font, ellipsize(font, dimLabel, dimMax), 0, 5, 0xFF2B2B2B, false);
            graphics.text(font, peakBadge, maxW - badgeW, 5, 0xFF3F5368, false);
        } else {
            graphics.text(font, ellipsize(font, dimLabel, maxW), 0, 5, 0xFF2B2B2B, false);
        }

        graphics.text(font, fitSummary(font, entry.summary(), maxW), 0, 15, 0xFF5A5A5A, false);
    }

    /**
     * Renders the recessed distribution graph and X-axis tick labels in graph-section-local coordinates
     * (origin at absolute {@code (0, GRAPH_SECTION_Y)}).
     */
    public static void renderGraphLocal(GuiGraphicsExtractor graphics, NativeOrePlacements.OreGenEntry entry,
                                        int mouseXLocal, int mouseYLocal) {
        Font font = Minecraft.getInstance().font;
        int boxRight = BOX_X + BOX_W;
        int boxBottom = BOX_Y_LOCAL + BOX_H;

        // Classic Minecraft recessed frame.
        graphics.fill(BOX_X, BOX_Y_LOCAL, boxRight, boxBottom, 0xFF171B22);
        graphics.fill(BOX_X, BOX_Y_LOCAL, boxRight - 1, BOX_Y_LOCAL + 1, 0xFF373737);
        graphics.fill(BOX_X, BOX_Y_LOCAL, BOX_X + 1, boxBottom - 1, 0xFF373737);
        graphics.fill(BOX_X, boxBottom - 1, boxRight, boxBottom, 0xFFFFFFFF);
        graphics.fill(boxRight - 1, BOX_Y_LOCAL, boxRight, boxBottom, 0xFFFFFFFF);

        int plotMinY = entry.plotMinY();
        int plotMaxY = entry.plotMaxY();
        if (plotMaxY <= plotMinY) {
            plotMinY = entry.minY();
            plotMaxY = Math.max(plotMinY + 1, entry.maxY());
        }
        double span = plotMaxY - plotMinY;
        byte[] bins = effectiveBins(entry, plotMinY, plotMaxY);

        // Horizontal reference guides (peak 100%, 50%, baseline 0%).
        graphics.fill(PLOT_X, PLOT_Y_LOCAL, PLOT_X + PLOT_W, PLOT_Y_LOCAL + 1, 0x16FFFFFF);
        graphics.fill(PLOT_X, PLOT_Y_LOCAL + PLOT_H / 2, PLOT_X + PLOT_W, PLOT_Y_LOCAL + PLOT_H / 2 + 1, 0x20FFFFFF);
        graphics.fill(PLOT_X, PLOT_BOTTOM_LOCAL, PLOT_X + PLOT_W, PLOT_BOTTOM_LOCAL + 1, 0x38FFFFFF);

        // Vertical gridlines for clean round Y ticks (left = high Y, right = low/negative Y).
        List<Integer> ticks = OreDistributionGraph.computeAxisTicks(plotMinY, plotMaxY);
        for (int tick : ticks) {
            int gx = yToPlotX(tick, plotMaxY, span);
            if (gx > PLOT_X && gx < PLOT_X + PLOT_W - 1) {
                graphics.fill(gx, PLOT_Y_LOCAL, gx + 1, PLOT_BOTTOM_LOCAL, 0x1CFFFFFF);
            }
        }

        // Overworld Y = 0 deepslate transition marker (subtle dashed cool-blue line).
        boolean showZeroMarker = OVERWORLD.equals(entry.dimension()) && plotMinY < 0 && plotMaxY > 0;
        if (showZeroMarker) {
            int zx = yToPlotX(0, plotMaxY, span);
            for (int dy = PLOT_Y_LOCAL; dy < PLOT_BOTTOM_LOCAL; dy += 4) {
                int segEnd = Math.min(PLOT_BOTTOM_LOCAL, dy + 2);
                graphics.fill(zx, dy, zx + 1, segEnd, 0x787AB6FF);
            }
        }

        // Filled gradient area curve + continuous bright top outline (left = plotMaxY, right = plotMinY).
        int accent = accentRgb(entry.oreBlock());
        int fillTop = (0xC6 << 24) | accent;
        int fillBottom = (0x24 << 24) | accent;
        int lineColor = 0xFF000000 | brighten(accent, 1.28f);

        int prevTopY = -1;
        boolean prevActive = false;
        for (int px = 0; px < PLOT_W; px++) {
            double screenT = PLOT_W > 1 ? px / (double) (PLOT_W - 1) : 0.0;
            double binT = 1.0 - screenT;
            double norm = OreDistributionGraph.sampleNormalized(bins, binT);
            int barH = norm <= 0.002 ? 0 : Math.max(1, (int) Math.round(norm * (PLOT_H - 1)));
            int colX = PLOT_X + px;
            int topY = PLOT_BOTTOM_LOCAL - barH;
            if (barH > 0) {
                if (barH > 1) {
                    graphics.fillGradient(colX, topY, colX + 1, PLOT_BOTTOM_LOCAL, fillTop, fillBottom);
                }
                graphics.fill(colX, topY, colX + 1, topY + 1, lineColor);
            }
            if (px > 0 && (prevActive || barH > 0)) {
                int yFrom = prevActive ? prevTopY : PLOT_BOTTOM_LOCAL;
                int yTo = barH > 0 ? topY : PLOT_BOTTOM_LOCAL;
                if (Math.abs(yTo - yFrom) > 1) {
                    int lo = Math.min(yFrom, yTo);
                    int hi = Math.max(yFrom, yTo);
                    int edgeX = yTo < yFrom ? colX : colX - 1;
                    graphics.fill(edgeX, lo, edgeX + 1, hi + 1, lineColor);
                }
            }
            prevTopY = topY;
            prevActive = barH > 0;
        }

        // Peak marker dot (shown when the curve has a distinct peak rather than flat uniform).
        if (!isFlatUniform(entry)) {
            double peakCenter = 0.5 * (entry.peakMinY() + entry.peakMaxY());
            double peakBinT = Math.max(0.0, Math.min(1.0, (peakCenter - plotMinY) / span));
            int peakX = yToPlotX(peakCenter, plotMaxY, span);
            double peakNorm = OreDistributionGraph.sampleNormalized(bins, peakBinT);
            int peakBarH = Math.max(1, (int) Math.round(peakNorm * (PLOT_H - 1)));
            int peakY = PLOT_BOTTOM_LOCAL - peakBarH;
            graphics.fill(peakX - 1, peakY - 1, peakX + 2, peakY + 2, 0xDD11151C);
            graphics.fill(peakX, peakY - 1, peakX + 1, peakY + 2, lineColor);
            graphics.fill(peakX - 1, peakY, peakX + 2, peakY + 1, lineColor);
            graphics.fill(peakX, peakY, peakX + 1, peakY + 1, 0xFFFFFFFF);
        }

        // Interactive hover crosshair inside the graph frame.
        if (isInsideGraphLocal(mouseXLocal, mouseYLocal)) {
            int cx = Math.max(PLOT_X, Math.min(PLOT_X + PLOT_W - 1, mouseXLocal));
            double screenT = PLOT_W > 1 ? (cx - PLOT_X) / (double) (PLOT_W - 1) : 0.0;
            double binT = 1.0 - screenT;
            double norm = OreDistributionGraph.sampleNormalized(bins, binT);
            int barH = norm <= 0.002 ? 0 : Math.max(1, (int) Math.round(norm * (PLOT_H - 1)));
            graphics.fill(cx, PLOT_Y_LOCAL, cx + 1, PLOT_BOTTOM_LOCAL, 0x88FFFFFF);
            if (barH > 0) {
                int cy = PLOT_BOTTOM_LOCAL - barH;
                graphics.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFF10141A);
                graphics.fill(cx, cy, cx + 1, cy + 1, 0xFFFFFFFF);
            }
        }

        // X-axis tick marks & Y-level numbers underneath the plot frame.
        if (font != null) {
            renderAxisLabels(graphics, font, ticks, plotMinY, plotMaxY, span, showZeroMarker);
        }
    }

    private static void renderAxisLabels(GuiGraphicsExtractor graphics, Font font, List<Integer> ticks,
                                         int plotMinY, int plotMaxY, double span, boolean highlightZero) {
        int lastRight = Integer.MIN_VALUE;
        int maxRight = PANEL_WIDTH - 4;
        String rightLabel = Integer.toString(plotMinY);
        int rightLabelLeft = maxRight - font.width(rightLabel);

        // Render descending: plotMaxY on the left down to plotMinY (negative) on the right.
        for (int i = ticks.size() - 1; i >= 0; i--) {
            int tick = ticks.get(i);
            boolean isLeftmost = i == ticks.size() - 1;
            boolean isRightmost = i == 0;
            int gx = yToPlotX(tick, plotMaxY, span);
            String label = Integer.toString(tick);
            int w = font.width(label);
            int drawX;
            if (isLeftmost) {
                drawX = BOX_X;
            } else if (isRightmost) {
                drawX = maxRight - w;
            } else {
                drawX = Math.max(BOX_X, Math.min(maxRight - w, gx - w / 2));
            }
            if (!isLeftmost && drawX < lastRight + 4) continue;
            if (!isRightmost && drawX + w + 4 > rightLabelLeft) continue;

            int color = (highlightZero && tick == 0) ? 0xFF2D5588 : 0xFF555555;
            graphics.fill(gx, BOX_Y_LOCAL + BOX_H, gx + 1, BOX_Y_LOCAL + BOX_H + 2, 0xFF666666);
            graphics.text(font, label, drawX, AXIS_LABEL_Y_LOCAL, color, false);
            lastRight = drawX + w;
        }
    }

    /** Returns rich tooltip components when hovering over the graph (recipe-local coordinates). */
    public static List<Component> tooltipLines(NativeOrePlacements.OreGenEntry entry, int mouseX, int mouseY) {
        int localY = mouseY - GRAPH_SECTION_Y;
        if (!isInsideGraphLocal(mouseX, localY)) {
            return List.of();
        }
        int plotMinY = entry.plotMinY();
        int plotMaxY = entry.plotMaxY();
        if (plotMaxY <= plotMinY) {
            plotMinY = entry.minY();
            plotMaxY = Math.max(plotMinY + 1, entry.maxY());
        }
        int cx = Math.max(PLOT_X, Math.min(PLOT_X + PLOT_W - 1, mouseX));
        double screenT = PLOT_W > 1 ? (cx - PLOT_X) / (double) (PLOT_W - 1) : 0.0;
        double binT = 1.0 - screenT;
        int hoverY = (int) Math.round(plotMinY + binT * (plotMaxY - plotMinY));
        byte[] bins = effectiveBins(entry, plotMinY, plotMaxY);
        int pct = (int) Math.round(OreDistributionGraph.sampleNormalized(bins, binT) * 100.0);

        List<Component> lines = new ArrayList<>(4);
        if (pct > 0) {
            lines.add(Component.literal("Y = " + hoverY + " ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal("(" + pct + "% of peak)").withStyle(ChatFormatting.AQUA)));
        } else {
            lines.add(Component.literal("Y = " + hoverY + " ")
                .withStyle(ChatFormatting.WHITE)
                .append(Component.literal("(No generation)").withStyle(ChatFormatting.DARK_GRAY)));
        }

        if (isFlatUniform(entry)) {
            lines.add(Component.literal("Best: Uniform across range").withStyle(ChatFormatting.GRAY));
        } else if (entry.peakMinY() == entry.peakMaxY()) {
            lines.add(Component.literal("Best: Y " + entry.peakMinY()).withStyle(ChatFormatting.GOLD));
        } else {
            lines.add(Component.literal("Best: Y " + entry.peakMinY() + " .. " + entry.peakMaxY())
                .withStyle(ChatFormatting.GOLD));
        }

        lines.add(Component.literal("Range: Y " + entry.minY() + " .. " + entry.maxY()
            + " (" + entry.distribution() + ")").withStyle(ChatFormatting.GRAY));

        if (OVERWORLD.equals(entry.dimension())) {
            String layer = hoverY < 0
                ? "Deepslate layer"
                : (hoverY <= 7 ? "Stone / Deepslate transition" : "Stone layer");
            lines.add(Component.literal(layer).withStyle(ChatFormatting.DARK_GRAY));
        }
        return lines;
    }

    /** EMI tooltip helper converting components to {@link ClientTooltipComponent}. */
    public static List<ClientTooltipComponent> emiTooltip(NativeOrePlacements.OreGenEntry entry, int mouseX, int mouseY) {
        List<Component> lines = tooltipLines(entry, mouseX, mouseY);
        if (lines.isEmpty()) return List.of();
        List<ClientTooltipComponent> out = new ArrayList<>(lines.size());
        for (Component line : lines) {
            out.add(ClientTooltipComponent.create(line.getVisualOrderText()));
        }
        return out;
    }

    private static boolean isInsideGraphLocal(int mx, int myLocal) {
        return mx >= BOX_X + 1 && mx < BOX_X + BOX_W - 1
            && myLocal >= BOX_Y_LOCAL + 1 && myLocal < BOX_Y_LOCAL + BOX_H - 1;
    }

    private static int yToPlotX(double y, int plotMaxY, double span) {
        double frac = span <= 0.0 ? 0.5 : (plotMaxY - y) / span;
        int offset = (int) Math.round(Math.max(0.0, Math.min(1.0, frac)) * (PLOT_W - 1));
        return PLOT_X + offset;
    }

    private static boolean isFlatUniform(NativeOrePlacements.OreGenEntry entry) {
        int activeSpan = Math.max(0, entry.maxY() - entry.minY());
        int peakSpan = Math.max(0, entry.peakMaxY() - entry.peakMinY());
        return activeSpan > 0 && peakSpan >= activeSpan * 0.85;
    }

    private static String compactPeakBadge(NativeOrePlacements.OreGenEntry entry) {
        if ("surface".equals(entry.distribution())) {
            return "Surface";
        }
        if (isFlatUniform(entry)) {
            return "Uniform";
        }
        if (entry.peakMinY() == entry.peakMaxY()) {
            return "Peak Y " + entry.peakMinY();
        }
        return "Peak " + entry.peakMinY() + ".." + entry.peakMaxY();
    }

    private static byte[] effectiveBins(NativeOrePlacements.OreGenEntry entry, int plotMinY, int plotMaxY) {
        byte[] bins = entry.densityBins();
        if (bins.length > 0) return bins;
        // Fallback when an entry was constructed without precomputed bins: flat uniform bar over [minY, maxY].
        byte[] fallback = new byte[OreDistributionGraph.BIN_COUNT];
        double span = Math.max(1.0, plotMaxY - plotMinY);
        for (int i = 0; i < fallback.length; i++) {
            double y = plotMinY + ((i + 0.5) / fallback.length) * span;
            if (y >= entry.minY() && y <= entry.maxY()) {
                fallback[i] = (byte) 255;
            }
        }
        return fallback;
    }

    static int accentRgb(Identifier oreBlock) {
        String family = MaterialFamilies.family(oreBlock);
        if (family != null && ORE_ACCENTS.containsKey(family)) {
            return ORE_ACCENTS.get(family);
        }
        String path = oreBlock.getPath();
        for (var e : ORE_ACCENTS.entrySet()) {
            if (path.contains(e.getKey())) {
                return e.getValue();
            }
        }
        // Deterministic bright HSL fallback for custom pack materials.
        int hash = Math.abs((family != null ? family : path).hashCode());
        float hue = (hash % 360) / 360.0f;
        return hslToRgb(hue, 0.62f, 0.66f);
    }

    private static int brighten(int rgb, float factor) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * factor));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * factor));
        int b = Math.min(255, Math.round((rgb & 0xFF) * factor));
        return (r << 16) | (g << 8) | b;
    }

    private static int hslToRgb(float h, float s, float l) {
        float c = (1.0f - Math.abs(2.0f * l - 1.0f)) * s;
        float x = c * (1.0f - Math.abs((h * 6.0f) % 2.0f - 1.0f));
        float m = l - c / 2.0f;
        float rf, gf, bf;
        int sector = (int) (h * 6.0f) % 6;
        switch (sector) {
            case 0 -> { rf = c; gf = x; bf = 0; }
            case 1 -> { rf = x; gf = c; bf = 0; }
            case 2 -> { rf = 0; gf = c; bf = x; }
            case 3 -> { rf = 0; gf = x; bf = c; }
            case 4 -> { rf = x; gf = 0; bf = c; }
            default -> { rf = c; gf = 0; bf = x; }
        }
        int r = Math.max(0, Math.min(255, Math.round((rf + m) * 255.0f)));
        int g = Math.max(0, Math.min(255, Math.round((gf + m) * 255.0f)));
        int b = Math.max(0, Math.min(255, Math.round((bf + m) * 255.0f)));
        return (r << 16) | (g << 8) | b;
    }

    /** Fits the summary line into {@code maxWidth}, keeping any trailing {@code · x...} multiplier readable. */
    public static String fitSummary(Font font, String summary, int maxWidth) {
        if (font.width(summary) <= maxWidth) {
            return summary;
        }
        String compact = summary.replace(" features", " veins").replace(" feature", " vein");
        if (font.width(compact) <= maxWidth) {
            return compact;
        }
        int multIdx = compact.lastIndexOf(" · x");
        if (multIdx > 0) {
            String prefix = compact.substring(0, multIdx);
            String suffix = compact.substring(multIdx);
            int suffixW = font.width(suffix);
            if (suffixW + 16 < maxWidth) {
                return ellipsize(font, prefix, maxWidth - suffixW) + suffix;
            }
        }
        return ellipsize(font, compact, maxWidth);
    }

    public static String ellipsize(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int ellipsisWidth = font.width("...");
        if (maxWidth <= ellipsisWidth) {
            return "...";
        }
        return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth) + "...";
    }

    public static String formatDimension(Identifier dim) {
        return switch (dim.toString()) {
            case "minecraft:overworld" -> "Overworld";
            case "minecraft:the_nether" -> "The Nether";
            case "minecraft:the_end" -> "The End";
            default -> {
                String[] parts = dim.getPath().split("[_/]");
                StringBuilder out = new StringBuilder();
                for (String p : parts) {
                    if (p.isEmpty()) continue;
                    if (!out.isEmpty()) out.append(' ');
                    out.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
                }
                yield out.isEmpty() ? dim.toString() : out.toString();
            }
        };
    }
}
