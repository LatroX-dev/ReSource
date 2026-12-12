package dev.latrox.resourceunified.migration;

import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaterialOriginsStorageTest {
    private static final String CANONICAL = "resourceunified:tin_ingot";
    private static final Map<String, String> FORWARD = Map.of(
        "a:tin_ingot", CANONICAL, "b:tin_ingot", CANONICAL);
    private static final Map<String, String> RETURN = Map.of(CANONICAL, "a:tin_ingot");

    private static CompoundTag install(CompoundTag root) {
        var ledger = new CompoundTag();
        MaterialOrigins.capture(root, ledger, FORWARD, Map.of(), RETURN, Map.of());
        assertTrue(MaterialNbt.rewrite(root, FORWARD, Map.of(), false));
        var repeat = ledger.copy();
        MaterialOrigins.capture(root, repeat, FORWARD, Map.of(), RETURN, Map.of());
        assertEquals(ledger, repeat);
        return ledger;
    }

    private static boolean remove(CompoundTag root, CompoundTag ledger, boolean hasB) {
        boolean restored = MaterialOrigins.restore(root, ledger, FORWARD, Map.of(), RETURN, Map.of(),
            new MaterialOrigins.RegistryAccess() {
                public boolean hasItem(Identifier id) {
                    return FORWARD.containsKey(id.toString()) && (hasB || id.getNamespace().equals("a"));
                }
                public boolean hasBlock(Identifier id) { return false; }
                public boolean blockRetainsProperties(Identifier id, CompoundTag state) { return false; }
            });
        MaterialNbt.rewrite(root, RETURN, Map.of(), true);
        return restored;
    }

    @Test
    void dankStorageRestoresOversizedStacksAndFiltersByInventoryIdAndSlot() throws Exception {
        var root = TagParser.parseCompoundFully("""
            {data:{datas:[
                {id:41,contents:{Items:[{Slot:0b,id:"b:tin_ingot",count:500000}],
                              GhostItems:[{Slot:1b,id:"a:tin_ingot",count:1}]}},
                {id:57,contents:{Items:[{Slot:0b,id:"a:tin_ingot",count:500000}],
                              GhostItems:[{Slot:1b,id:"b:tin_ingot",count:1}]}}
            ]}}
            """);
        var expected = root.copy();
        var ledger = install(root);
        for (var doc : new CompoundTag[]{root, expected}) {
            var records = doc.getCompoundOrEmpty("data").getListOrEmpty("datas");
            records.add(records.remove(0));
        }
        assertTrue(remove(root, ledger, true));
        assertEquals(expected, root);
    }

    @Test
    void changedQuantityOrUnavailableProviderFallsBackSafely() throws Exception {
        var root = TagParser.parseCompoundFully("""
            {data:{contents:{Items:[{Slot:0b,id:"b:tin_ingot",count:500000}]}}}
            """);
        var ledger = install(root);
        assertFalse(ledger.isEmpty());
        var missing = root.copy();
        assertFalse(remove(missing, ledger, false));
        assertEquals("a:tin_ingot", dankStack(missing).getStringOr("id", ""));
        dankStack(root).putInt("count", 500001);
        assertFalse(remove(root, ledger, true));
        assertEquals("a:tin_ingot", dankStack(root).getStringOr("id", ""));
        assertEquals(500001, dankStack(root).getIntOr("count", 0));
    }

    private static CompoundTag dankStack(CompoundTag root) {
        return root.getCompoundOrEmpty("data").getCompoundOrEmpty("contents")
            .getListOrEmpty("Items").getCompoundOrEmpty(0);
    }

    @Test
    void dankSelectedAndTopStacksRetainTheirOwnOrigins() throws Exception {
        var root = TagParser.parseCompoundFully("""
            {Inventory:[{id:"dankstorage:dank_7",Slot:1b,count:1,components:{
              "dankstorage:top_stack":{stack:{id:"b:tin_ingot",count:500000}},
              "dankstorage:total_selected":{selected:{id:"a:tin_ingot",count:500000}}
            }}]}
            """);
        var expected = root.copy();
        assertTrue(remove(root, install(root), true));
        assertEquals(expected, root);
    }

    @Test
    void omniAndBeyondStockIncludeLargeAmountsAndKeepFluidKeysIntact() throws Exception {
        var root = TagParser.parseCompoundFully("""
            {data:{inventory:{
              entries:[{key:{"#t":"ae2:i",id:"b:tin_ingot"},amount:[B;1b,0b,0b,0b,0b,0b,0b,0b,0b]}],
              error_entries:[{key:{"#t":"ae2:i",id:"b:tin_ingot"},amount:1234L}]},
              unified_storage:{stacks:[
               {key:{type:"beyonddimensions:stack_type/item",item:"b:tin_ingot"},amount:1234L},
               {key:{type:"beyonddimensions:stack_type/fluid",fluid:"b:tin_ingot"},amount:5000L}
              ]}}}
            """);
        var expected = root.copy();
        var ledger = install(root);
        var changed = root.copy();
        var entry = changed.getCompoundOrEmpty("data").getCompoundOrEmpty("inventory")
            .getListOrEmpty("entries").getCompoundOrEmpty(0);
        entry.putByteArray("amount", new byte[]{2,0,0,0,0,0,0,0,0});
        assertTrue(remove(changed, ledger, true));
        assertEquals("a:tin_ingot", entry.getCompoundOrEmpty("key").getStringOr("id", ""));
        assertTrue(remove(root, ledger, true));
        assertEquals(expected, root);
    }

    @Test
    void mergedDigitalStockNeverInheritsOneSuppliersOrigin() throws Exception {
        var root = TagParser.parseCompoundFully("""
            {data:{inventory:{entries:[
              {key:{"#t":"ae2:i",id:"a:tin_ingot"},amount:[B;10b]},
              {key:{"#t":"ae2:i",id:"b:tin_ingot"},amount:[B;20b]}]},
              unified_storage:{stacks:[
               {key:{type:"beyonddimensions:stack_type/item",item:"a:tin_ingot"},amount:3L},
               {key:{type:"beyonddimensions:stack_type/item",item:"b:tin_ingot"},amount:4L}
              ]}}}
            """);
        var ledger = install(root);
        assertTrue(ledger.isEmpty());
        assertFalse(remove(root, ledger, true));
        var data = root.getCompoundOrEmpty("data");
        var entries = data.getCompoundOrEmpty("inventory").getListOrEmpty("entries");
        var stacks = data.getCompoundOrEmpty("unified_storage").getListOrEmpty("stacks");
        assertEquals(1, entries.size());
        assertArrayEquals(new byte[]{30}, entries.getCompoundOrEmpty(0).getByteArray("amount").orElseThrow());
        assertEquals(1, stacks.size());
        assertEquals(7, stacks.getCompoundOrEmpty(0).getLongOr("amount", 0));
    }
}
