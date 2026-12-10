package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.pack.MaterialForm;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MissingMaterialItemsTest {

    @Test
    void rejectsOverlappingOrEmptyMaterialPathsWithoutThrowing() {
        assertNull(MissingMaterialItems.materialFromPath("raw_block"));
        assertNull(MissingMaterialItems.formKeyFromPath("raw_block"));
        assertNull(MissingMaterialItems.materialFromPath("raw__block"));
        assertNull(MissingMaterialItems.formKeyFromPath("raw__block"));
        assertNull(MissingMaterialItems.materialFromPath("_block"));
        assertNull(MissingMaterialItems.materialFromPath("_ingot"));
        assertNull(MissingMaterialItems.materialFromPath("_nugget"));
        assertNull(MissingMaterialItems.materialFromPath("_dust"));
        assertNull(MissingMaterialItems.materialFromPath("_gem"));
        assertNull(MissingMaterialItems.materialFromPath("raw_"));
        assertNull(MissingMaterialItems.formKeyFromPath("_block"));
        assertNull(MissingMaterialItems.formKeyFromPath("raw_"));
    }

    @Test
    void extractsStandardMaterialAndFormKeys() {
        assertEquals("tin", MissingMaterialItems.materialFromPath("raw_tin_block"));
        assertEquals("raw_block", MissingMaterialItems.formKeyFromPath("raw_tin_block"));
        assertEquals("steel", MissingMaterialItems.materialFromPath("steel_block"));
        assertEquals("block", MissingMaterialItems.formKeyFromPath("steel_block"));
        assertEquals("silver", MissingMaterialItems.materialFromPath("silver_ingot"));
        assertEquals("ingot", MissingMaterialItems.formKeyFromPath("silver_ingot"));
        assertEquals("lead", MissingMaterialItems.materialFromPath("lead_nugget"));
        assertEquals("nugget", MissingMaterialItems.formKeyFromPath("lead_nugget"));
        assertEquals("sulfur", MissingMaterialItems.materialFromPath("sulfur_dust"));
        assertEquals("dust", MissingMaterialItems.formKeyFromPath("sulfur_dust"));
        assertEquals("peridot", MissingMaterialItems.materialFromPath("peridot_gem"));
        assertEquals("gem", MissingMaterialItems.formKeyFromPath("peridot_gem"));
        assertEquals("uranium", MissingMaterialItems.materialFromPath("raw_uranium"));
        assertEquals("raw", MissingMaterialItems.formKeyFromPath("raw_uranium"));
    }

    @Test
    void ignoresGroupingTagStorageBlocksRawAndNestedPaths() {
        assertNull(MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks", "raw"}, MaterialForm.BLOCK));
        assertNull(MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks", "raw_"}, MaterialForm.RAW_BLOCK));
        assertNull(MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks", "raw/tin"}, MaterialForm.BLOCK));
        assertNull(MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks"}, MaterialForm.BLOCK));
        assertEquals("tin", MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks", "raw_tin"}, MaterialForm.RAW_BLOCK));
        assertEquals("tin", MissingMaterialItems.tagMaterialKey(new String[]{"storage_blocks", "tin"}, MaterialForm.BLOCK));
        assertEquals("silver", MissingMaterialItems.tagMaterialKey(new String[]{"ingots", "silver"}, MaterialForm.INGOT));
    }
}
