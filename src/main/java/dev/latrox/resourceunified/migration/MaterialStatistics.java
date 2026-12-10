package dev.latrox.resourceunified.migration;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.util.StrictJsonParser;

/** Material keys in vanilla's registry-backed player statistics. */
final class MaterialStatistics {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Set<String> ITEM_TYPES = Set.of("minecraft:crafted", "minecraft:used", "minecraft:broken",
        "minecraft:picked_up", "minecraft:dropped");

    private MaterialStatistics() {}

    static boolean rewrite(Path stagedFile, Map<String, String> items, Map<String, String> blocks, boolean remove)
            throws IOException {
        JsonElement json;
        try (var reader = Files.newBufferedReader(stagedFile)) {
            json = StrictJsonParser.parse(reader);
        } catch (JsonParseException e) {
            throw new IOException("Malformed player statistics " + stagedFile, e);
        }
        if (!json.isJsonObject()) throw new IOException("Expected a player statistics object");
        JsonElement groups = json.getAsJsonObject().get("stats");
        if (groups == null) return false;
        if (!groups.isJsonObject()) throw new IOException("Invalid player statistics groups");
        boolean changed = false;
        for (var entry : groups.getAsJsonObject().entrySet()) {
            String type = entry.getKey();
            boolean mined = type.equals("minecraft:mined");
            if (!mined && !ITEM_TYPES.contains(type)) continue;
            if (!entry.getValue().isJsonObject()) throw new IOException("Invalid statistics group " + type);
            changed |= migrateGroup(type, entry.getValue().getAsJsonObject(), mined ? blocks : items, remove);
        }
        if (!changed) return false;
        Path tmp = Files.createTempFile(stagedFile.toAbsolutePath().getParent(), ".resourceunified-stats-", ".tmp");
        try {
            Files.writeString(tmp, JSON.toJson(json) + "\n");
            try {
                Files.move(tmp, stagedFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, stagedFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return true;
    }

    private static final Set<String> EPHEMERAL_CARRIERS = Set.of(
        "resourceunified:preserved_material", "resourceunified:preserved_ore");

    private static boolean migrateGroup(String type, JsonObject counters, Map<String, String> mapping,
                                        boolean remove) throws IOException {
        var additions = new LinkedHashMap<String, Long>();
        var replaced = new ArrayList<String>();
        for (var entry : counters.entrySet()) {
            String from = entry.getKey();
            if (dev.latrox.resourceunified.pack.PackConfig.isProtectedId(from)) continue;
            if (remove && EPHEMERAL_CARRIERS.contains(from)) {
                replaced.add(from);
                continue;
            }
            String to = mapping.get(from);
            if (remove && from.startsWith("resourceunified:") && (to == null || to.startsWith("resourceunified:"))) {
                throw new IOException("No surviving statistics target for " + type + " / " + from);
            }
            if (to == null || from.equals(to)) continue;
            additions.merge(to, (long) count(type, from, entry.getValue()), Long::sum);
            replaced.add(from);
        }
        replaced.forEach(counters::remove);
        for (var entry : additions.entrySet()) {
            String id = entry.getKey();
            long total = entry.getValue();
            if (counters.has(id)) total += count(type, id, counters.get(id));
            if (total < Integer.MIN_VALUE || total > Integer.MAX_VALUE) {
                throw new IOException("Player statistic exceeds vanilla integer range for " + type + " / " + id);
            }
            counters.addProperty(id, (int) total);
        }
        return !replaced.isEmpty();
    }

    private static int count(String type, String key, JsonElement value) throws IOException {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try { return value.getAsBigDecimal().intValueExact(); }
            catch (ArithmeticException | NumberFormatException e) {
                throw new IOException("Invalid player count for " + type + " / " + key, e);
            }
        }
        throw new IOException("Expected a numeric player count for " + type + " / " + key);
    }
}
