package dev.latrox.resourceunified;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.storage.loot.LootTable;

final class NativeMiningDrops {
    private NativeMiningDrops() {}

    static Set<Identifier> includeDrops(MinecraftServer server, Set<Identifier> ores) {
        var ids = new HashSet<>(ores);
        var pending = new ArrayDeque<ResourceKey<LootTable>>();
        var seen = new HashSet<ResourceKey<LootTable>>();
        for (var ore : ores) {
            BuiltInRegistries.BLOCK.get(ore).flatMap(h -> h.value().getLootTable()).ifPresent(pending::add);
        }
        var registry = server.reloadableRegistries();
        var ops = registry.lookup().createSerializationContext(JsonOps.INSTANCE);
        while (!pending.isEmpty()) {
            var key = pending.remove();
            if (seen.add(key)) {
                LootTable.DIRECT_CODEC.encodeStart(ops, registry.getLootTable(key)).result()
                    .ifPresent(table -> readTable(table, ids, pending));
            }
        }
        return Set.copyOf(ids);
    }

    private static void readTable(JsonElement table, Set<Identifier> ids, ArrayDeque<ResourceKey<LootTable>> pending) {
        if (!table.isJsonObject()) return;
        var pools = table.getAsJsonObject().get("pools");
        if (pools == null || !pools.isJsonArray()) return;
        for (var pool : pools.getAsJsonArray()) {
            if (pool.isJsonObject()) readEntries(pool.getAsJsonObject().get("entries"), ids, pending);
        }
    }

    private static void readEntries(JsonElement entries, Set<Identifier> ids, ArrayDeque<ResourceKey<LootTable>> pending) {
        if (entries == null || !entries.isJsonArray()) return;
        for (var value : entries.getAsJsonArray()) {
            if (!value.isJsonObject()) continue;
            JsonObject entry = value.getAsJsonObject();
            var typeEl = entry.get("type");
            String type = typeEl != null && typeEl.isJsonPrimitive() && typeEl.getAsJsonPrimitive().isString()
                ? typeEl.getAsString() : "";
            if (type.equals("minecraft:item") || type.equals("minecraft:tag")) {
                var nameEl = entry.get("name");
                if (nameEl == null || !nameEl.isJsonPrimitive() || !nameEl.getAsJsonPrimitive().isString()) continue;
                var id = Identifier.tryParse(nameEl.getAsString());
                if (id == null) continue;
                if (type.equals("minecraft:tag")) {
                    BuiltInRegistries.ITEM.get(TagKey.create(Registries.ITEM, id)).stream()
                        .flatMap(HolderSet::stream).map(Holder::value).map(BuiltInRegistries.ITEM::getKey)
                        .forEach(ids::add);
                } else {
                    ids.add(id);
                }
            } else if (type.equals("minecraft:loot_table")) {
                var nested = entry.get("value");
                if (nested == null || nested.isJsonNull()) continue;
                if (nested.isJsonPrimitive() && nested.getAsJsonPrimitive().isString()) {
                    var tableId = Identifier.tryParse(nested.getAsString());
                    if (tableId != null) {
                        pending.add(ResourceKey.create(Registries.LOOT_TABLE, tableId));
                    }
                } else {
                    readTable(nested, ids, pending);
                }
            } else {
                readEntries(entry.get("children"), ids, pending);
            }
        }
    }
}
