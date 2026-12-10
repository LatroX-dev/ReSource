package dev.latrox.resourceunified.pack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RecipeReferenceScannerTest {
    private static Identifier id(String raw) {
        return Identifier.parse(raw);
    }

    @Test
    void extractsRecipeIdsFromQuestAndGuidebookFormatsWithoutFalsePositives() {
        Set<Identifier> found = new HashSet<>();

        // Embers Questing JSON
        RecipeReferenceScanner.extractFromJson("""
            {
              "title": "Steel for Industry",
              "elements": [
                {"type": "item", "item": "resourceunified:steel_ingot"},
                {"type": "recipe", "recipe": "mekanism:processing/steel/ingot/from_block", "icon": "resourceunified:steel_ingot"}
              ]
            }
            """, found);

        // Patchouli JSON (recipe + recipe2; ignores icon)
        RecipeReferenceScanner.extractFromJson("""
            {
              "icon": "botania:blaze_block",
              "pages": [
                {"type": "crafting", "recipe": "botania:blaze_block", "recipe2": "hextale:zinc_ingot_from_nuggets"},
                {"type": "patchouli:smelting", "recipe": "hextale:zinc_ingot_from_smelting_sphalerite_ore"}
              ]
            }
            """, found);

        // Modonomicon JSON (recipe_id_1 + recipe_id_2)
        RecipeReferenceScanner.extractFromJson("""
            {
              "type": "modonomicon:crafting_recipe",
              "recipe_id_1": "occultism:crafting/silver_block",
              "recipe_id_2": "occultism:smelting/silver_ingot_from_raw"
            }
            """, found);

        // FTB Quests SNBT
        RecipeReferenceScanner.extractFromSnbt("""
            {
              tasks: [
                { type: "crafting", recipe: "ftbpack:custom_gear" },
                { type: "crafting", recipes: ["moda:wire_a", "modb:wire_b"] }
              ]
            }
            """, found);

        // GuideME / AE2 Guide Markdown (extracts <Recipe id="...">, ignores <RecipeFor id="...">)
        RecipeReferenceScanner.extractFromMarkdown("""
            # Guide
            <Recipe id="ae2:network/blocks/controller" />
            <RecipeFor id="ae2:certus_quartz_crystal" />
            """, found);

        assertEquals(Set.of(
            id("mekanism:processing/steel/ingot/from_block"),
            id("botania:blaze_block"),
            id("hextale:zinc_ingot_from_nuggets"),
            id("hextale:zinc_ingot_from_smelting_sphalerite_ore"),
            id("occultism:crafting/silver_block"),
            id("occultism:smelting/silver_ingot_from_raw"),
            id("ftbpack:custom_gear"),
            id("moda:wire_a"),
            id("modb:wire_b"),
            id("ae2:network/blocks/controller")
        ), found);
        assertFalse(found.contains(id("resourceunified:steel_ingot")));
        assertFalse(found.contains(id("ae2:certus_quartz_crystal")));
    }

    @Test
    void scansDirectoriesAndZippedGuideResourcePacks(@TempDir Path tempDir) throws Exception {
        Path questFile = tempDir.resolve("config/embersquesting/books/main/q1.json");
        Files.createDirectories(questFile.getParent());
        Files.writeString(questFile, """
            {"type": "recipe", "recipe": "hextale:zinc_ingot_from_nuggets"}
            """, StandardCharsets.UTF_8);

        Path packZip = tempDir.resolve("config/paxi/resourcepacks/guides.zip");
        Files.createDirectories(packZip.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(packZip))) {
            zos.putNextEntry(new ZipEntry("assets/demo/patchouli_books/guide/en_us/entries/intro.json"));
            zos.write("""
                {"pages": [{"type": "crafting", "recipe": "demo:guide_recipe"}]}
                """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            // Non-guide JSON inside resourcepack must be ignored.
            zos.putNextEntry(new ZipEntry("assets/demo/models/item/ignored.json"));
            zos.write("""
                {"recipe": "demo:must_not_match"}
                """.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        Set<Identifier> found = new HashSet<>();
        RecipeReferenceScanner.scanDirectory(tempDir.resolve("config/embersquesting"), false, found);
        RecipeReferenceScanner.scanDirectory(tempDir.resolve("config/paxi/resourcepacks"), true, found);

        assertEquals(Set.of(
            id("hextale:zinc_ingot_from_nuggets"),
            id("demo:guide_recipe")
        ), found);
    }

    @Test
    void extractsRecipeIdsFromObjectElementsInsideJsonArrays() {
        Set<Identifier> found = new HashSet<>();
        RecipeReferenceScanner.extractFromJson("""
            {
              "recipes": [
                {"id": "moda:array_recipe_a"},
                {"recipe": "modb:array_recipe_b"}
              ]
            }
            """, found);
        assertEquals(Set.of(
            id("moda:array_recipe_a"),
            id("modb:array_recipe_b")
        ), found);
    }
}
