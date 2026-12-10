package dev.latrox.resourceunified.migration;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;

/** Local pack-author proof of the specific old instance, world settings, mappings and replacement data. */
record DirectImportProfile(String id, Set<String> profileAliases, String hash, int dataVersion, Set<String> providers,
                           String mappingHash, String retainedHash, List<Variant> variants, boolean automatic,
                           AutoMatchMode autoMatchMode, Set<String> sourceIdentityMods,
                           Map<String, PreviousProfile> previousProfiles) {
    enum AutoMatchMode { STRICT, PROVIDERS }
    record PreviousProfile(String mappingHash, String retainedHash, String coreVersion) {}
    record Variant(Map<String,String> files, Map<String,String> optionalFiles, Map<String,String> trees,
                   Map<String,String> worldTrees, Set<String> requiredPacks, String packsHash, String modsHash, String worldModsHash) {}

    boolean matchesProfileId(String candidate) {
        return candidate != null && (id.equals(candidate) || profileAliases.contains(candidate));
    }

    static DirectImportProfile read(Path directory) throws IOException {
        var path = resolve(directory, "profile.json");
        if (!regular(path) || Files.size(path) > (4 << 20)) throw new IOException("Missing or oversized direct import profile");
        byte[] bytes = Files.readAllBytes(path);
        try {
            var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String id = json.get("profile").getAsString();
            int version = json.get("data_version").getAsInt();
            if (json.get("schema").getAsInt() != 1 || !id.matches("[A-Za-z0-9._-]{1,128}") || version <= 0)
                throw new IOException("Unsupported direct import profile");
            Set<String> providers = strings(json, "providers");
            if (providers.isEmpty() || !RetirementPolicy.SUPPORTED.containsAll(providers)) throw new IOException("Unknown material provider");
            AutoMatchMode autoMatchMode = AutoMatchMode.STRICT;
            if (json.has("auto_match_mode")) {
                var value = json.get("auto_match_mode");
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                    throw new IOException("auto_match_mode must be \"strict\" or \"providers\"");
                autoMatchMode = switch (value.getAsString()) {
                    case "strict" -> AutoMatchMode.STRICT;
                    case "providers" -> AutoMatchMode.PROVIDERS;
                    default -> throw new IOException("Unsupported auto_match_mode: " + value.getAsString());
                };
            }
            var variants = new ArrayList<Variant>();
            if (json.has("source_variants") || autoMatchMode == AutoMatchMode.STRICT) {
                for (var entry : json.getAsJsonArray("source_variants")) {
                    var v = entry.getAsJsonObject();
                    var files = table(v, "files", false);
                    var trees = table(v, "trees", true);
                    var worldTrees = table(v, "world_trees", true);
                    var required = strings(v, "required_world_packs");
                    boolean defaultPacks = v.get("world_packs_sha256").getAsString().equals("-");
                    if (files.isEmpty() || trees.isEmpty() || worldTrees.isEmpty() || defaultPacks != required.isEmpty())
                        throw new IOException("Incomplete instance and world fingerprint");
                    var optional = table(v, "optional_files", false);
                    for (String name : optional.keySet()) {
                        if (!name.matches("mods/[^/]+\\.jar") || files.containsKey(name))
                            throw new IOException("Invalid optional provider JAR path " + name);
                    }
                    variants.add(new Variant(files, optional, trees, worldTrees, required,
                        defaultPacks ? "-" : digest(v.get("world_packs_sha256")), digest(v.get("mods_sha256")),
                        digest(v.get("world_mods_sha256"))));
                }
            }
            if (variants.isEmpty() && autoMatchMode == AutoMatchMode.STRICT) throw new IOException("No supported source instance");
            boolean automatic = false;
            if (json.has("auto_on_open")) {
                var value = json.get("auto_on_open");
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
                    throw new IOException("auto_on_open must be a boolean");
                automatic = value.getAsBoolean();
            }
            var identity = json.has("source_identity_mods") ? strings(json, "source_identity_mods") : Set.<String>of();
            for (String mod : identity)
                if (!mod.matches("[a-z][a-z0-9_]{1,63}") || providers.contains(mod)
                        || Set.of("resourceunified", "minecraft", "neoforge").contains(mod))
                    throw new IOException("Expected a pack-specific source mod ID");
            var previous = new TreeMap<String, PreviousProfile>();
            if (json.has("previous_material_profiles")) {
                for (var entry : json.getAsJsonArray("previous_material_profiles")) {
                    var source = entry.getAsJsonObject();
                    var profileHash = digest(source.get("profile_sha256"));
                    var coreVersion = source.get("core_version").getAsString();
                    if (coreVersion.isBlank() || previous.putIfAbsent(profileHash, new PreviousProfile(
                            digest(source.get("mapping_sha256")), digest(source.get("retained_sha256")), coreVersion)) != null)
                        throw new IOException("Invalid or duplicate previous material profile");
                }
            }
            var profileAliases = json.has("profile_aliases") ? strings(json, "profile_aliases") : Set.<String>of();
            for (String alias : profileAliases) {
                if (!alias.matches("[A-Za-z0-9._-]{1,128}"))
                    throw new IOException("Invalid profile alias");
            }
            return new DirectImportProfile(id, profileAliases, hex(sha().digest(bytes)), version, providers,
                digest(json.get("mapping_sha256")), digest(json.get("retained_sha256")), List.copyOf(variants), automatic,
                autoMatchMode, identity, Map.copyOf(previous));
        } catch (RuntimeException e) {
            throw new IOException("Invalid direct import profile: " + e.getMessage(), e);
        }
    }

    private static String digest(JsonElement value) throws IOException {
        String result = value.getAsString();
        if (!result.matches("[0-9a-f]{64}")) throw new IOException("Invalid SHA-256 digest");
        return result;
    }

    private static Map<String,String> table(JsonObject obj, String field, boolean allowAbsent) throws IOException {
        if (field.equals("optional_files") && !obj.has(field)) return Map.of();
        var out = new TreeMap<String,String>();
        for (var entry : obj.getAsJsonObject(field).entrySet()) {
            validateName(entry.getKey());
            var value = entry.getValue();
            out.put(entry.getKey(), allowAbsent && value.getAsString().equals("-") ? "-" : digest(value));
        }
        return out;
    }

    private static Set<String> strings(JsonObject object, String field) throws IOException {
        var result = new TreeSet<String>();
        for (var e : object.getAsJsonArray(field)) {
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString() || e.getAsString().isBlank() || !result.add(e.getAsString()))
                throw new IOException("Invalid or repeated entry in " + field);
        }
        return Set.copyOf(result);
    }

    void verify(Path instance, Path world) throws IOException {
        if (variants.isEmpty()) throw new IOException("Manual direct import requires source_variants in profile.json");
        Path level = resolve(world, "level.dat");
        if (!regular(level)) throw new IOException("Select an existing, stopped world");
        var signature = WorldSignature.read(readLevel(level));
        if (signature.version() != dataVersion)
            throw new IOException("The selected world has a different Minecraft data version");
        var reasons = new ArrayList<String>();
        for (Variant variant : variants) {
            try {
                if (!signature.modsHash().equals(variant.worldModsHash)) throw new IOException("saved mod versions");
                if (!signature.matchesPacks(variant))
                    throw new IOException("saved datapack selection");
                verifyTrees(world, variant.worldTrees);
                verifyFiles(instance, variant.files, false);
                verifyFiles(instance, variant.optionalFiles, true);
                verifyTrees(instance, variant.trees);
                String actual = modsDigest(instance, variant.optionalFiles.keySet());
                if (!actual.equals(variant.modsHash)) throw new IOException("installed mod list");
                return;
            } catch (IOException mismatch) {
                reasons.add(mismatch.getMessage());
            }
        }
        throw new IOException("The selected instance or world does not match the migration profile (" + String.join(", ", reasons) + ")");
    }

    private static CompoundTag readLevel(Path level) throws IOException {
        var root = NbtIo.readCompressed(level, NbtAccounter.create(256L << 20));
        if (root.getCompound("Data").isEmpty()) throw new IOException("Missing world data");
        return root;
    }

    private record WorldSignature(int version, Map<String,String> mods, Set<String> enabled, String packs) {
        String modsHash() { return digestMap(mods); }

        boolean matchesPacks(Variant variant) {
            return enabled.containsAll(variant.requiredPacks) && packs.equals(variant.packsHash);
        }

        static WorldSignature read(CompoundTag root) throws IOException {
            var data = root.getCompound("Data")
                .orElseThrow(() -> new IOException("Missing world data"));
            var mods = root.getCompoundOrEmpty("fml").getList("LoadingModList").orElseThrow(() -> new IOException("Missing saved mod versions"));
            var versions = new TreeMap<String,String>();
            for (var entry : mods) {
                var mod = entry.asCompound().orElseThrow(() -> new IOException("Invalid saved mod version"));
                String modId = mod.getStringOr("ModId", "");
                String version = mod.getStringOr("ModVersion", "");
                if (modId.isEmpty() || version.isEmpty() || versions.putIfAbsent(modId, version) != null)
                    throw new IOException("Invalid or duplicate mod in saved world");
            }
            if (versions.isEmpty()) throw new IOException("Empty saved mod list");
            var enabled = new TreeSet<String>();
            String packs = "-";
            if (data.contains("DataPacks")) {
                var settings = data.getCompound("DataPacks").orElseThrow(() -> new IOException("Invalid saved pack configuration"));
                var packSha = sha();
                for (var key : List.of("Enabled", "Disabled")) {
                    for (var element : settings.getList(key).orElseThrow(() -> new IOException("Missing pack list: " + key))) {
                        if (!(element instanceof StringTag tag)) throw new IOException("Invalid pack ID");
                        String value = tag.asString().orElseThrow();
                        put(packSha, key.charAt(0) + "\0" + value + "\n");
                        if (key.equals("Enabled")) enabled.add(value);
                    }
                }
                packs = hex(packSha.digest());
            }
            return new WorldSignature(data.getIntOr("DataVersion", -1), versions, enabled, packs);
        }
    }

    record SourceLevel(String file, boolean usesPackDefaults) {}

    /** The in-place update authenticates the saved world; the pack launcher already replaced the old instance. */
    SourceLevel automaticLevel(Path world) throws IOException {
        Path primary = resolve(world, "level.dat");
        Path fallback = resolve(world, "level.dat_old");
        if (Files.notExists(primary, LinkOption.NOFOLLOW_LINKS) && Files.notExists(fallback, LinkOption.NOFOLLOW_LINKS)) return null;
        CompoundTag root = null;
        String name = "level.dat";
        if (regular(primary)) {
            try { root = readLevel(primary); }
            catch (IOException | RuntimeException unreadable) {
                if (!regular(fallback)) return null; // Vanilla will report its own unreadable world.
            }
        } else if (Files.exists(primary, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular level.dat");
        }
        if (root == null) {
            if (!regular(fallback)) return null;
            name = "level.dat_old";
            try { root = readLevel(fallback); }
            catch (IOException | RuntimeException unreadable) { return null; }
        }
        // Vanilla saves and saves already opened with the new mod set are unrelated to the legacy snapshot.
        var fml = root.getCompoundOrEmpty("fml");
        if (!fml.contains("LoadingModList")) return null;
        var signature = WorldSignature.read(root);
        var savedMods = signature.mods.keySet();
        if (savedMods.contains("resourceunified")) {
            // A world created with the previous pack had no import receipt. Only the opted-in
            // pack, with its own identity and a declared earlier version, can update that save.
            if (!sourceIdentityMods.isEmpty() && savedMods.containsAll(sourceIdentityMods)
                    && signature.version == dataVersion && java.util.Collections.disjoint(savedMods, providers)
                    && previousProfiles.values().stream().anyMatch(p -> p.coreVersion().equals(signature.mods.get("resourceunified"))))
                return new SourceLevel(name, true);
            return null;
        }
        if (autoMatchMode == AutoMatchMode.PROVIDERS) {
            if (java.util.Collections.disjoint(savedMods, providers)) return null;
            if (signature.version != dataVersion) {
                throw new IOException("Unsupported world data version (expected " + dataVersion + ", found " + signature.version + ")");
            }
            return new SourceLevel(name, false);
        }
        String modsHash = signature.modsHash();
        var candidates = variants.stream().filter(v -> modsHash.equals(v.worldModsHash)).toList();
        if (candidates.isEmpty()) {
            // An explicit pack-specific selection identifies a customized old pack. Its unverified rules must
            // not be silently replaced or opened with missing provider IDs.
            if ((!sourceIdentityMods.isEmpty() && savedMods.containsAll(sourceIdentityMods))
                    || variants.stream().anyMatch(v -> !v.requiredPacks.isEmpty() && signature.enabled.containsAll(v.requiredPacks)))
                throw new IOException("Unrecognized saved mod versions for automatic world migration");
            return null;
        }
        if (!savedMods.containsAll(providers)) throw new IOException("Missing saved source provider for world migration");
        if (signature.version != dataVersion) throw new IOException("Unsupported world data version (expected " + dataVersion + ", found " + signature.version + ")");
        var reasons = new java.util.LinkedHashSet<String>();
        for (var candidate : candidates) {
            if (!signature.matchesPacks(candidate)) {
                reasons.add("saved datapack selection");
                continue;
            }
            try {
                verifyTrees(world, candidate.worldTrees);
                return new SourceLevel(name, false);
            } catch (IOException mismatch) {
                reasons.add(mismatch.getMessage());
            }
        }
        throw new IOException("Unsupported saved world settings (" + String.join(", ", reasons) + ")");
    }

    private static void verifyFiles(Path base, Map<String,String> entries, boolean optional) throws IOException {
        for (var entry : entries.entrySet()) {
            Path file = resolve(base, entry.getKey());
            if (optional && Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!regular(file) || !entry.getValue().equals(WorldTransaction.hash(file))) throw new IOException(entry.getKey());
        }
    }

    private static void verifyTrees(Path base, Map<String,String> entries) throws IOException {
        for (var entry : entries.entrySet()) {
            Path dir = resolve(base, entry.getKey());
            if (!treeDigest(dir).equals(entry.getValue())) throw new IOException(entry.getKey());
        }
    }

    static String treeDigest(Path root) throws IOException {
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return "-";
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Expected directory " + root.getFileName());
        var files = new TreeMap<String,String>();
        try (var tree = Files.walk(root)) {
            for (var path : (Iterable<Path>)tree::iterator) {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!regular(path)) throw new IOException("Unexpected file in configuration: " + path.getFileName());
                String rel = root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                files.put(rel, WorldTransaction.hash(path));
            }
        }
        return digestMap(files);
    }

    static String modsDigest(Path instance, Set<String> optional) throws IOException {
        Path mods = resolve(instance, "mods");
        if (!Files.isDirectory(mods, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing original mods directory");
        var files = new TreeMap<String,String>();
        try (var list = Files.list(mods)) {
            for (var path : (Iterable<Path>)list::iterator) {
                String name = path.getFileName().toString();
                if (!name.endsWith(".jar")) continue;
                if (!regular(path)) throw new IOException("Invalid mod file " + name);
                if (!optional.contains("mods/" + name)) files.put(name, WorldTransaction.hash(path));
            }
        }
        return digestMap(files);
    }

    static String digestMap(Map<String,String> files) {
        var hash = sha();
        new TreeMap<>(files).forEach((path, value) -> put(hash, path + "\0" + value + "\n"));
        return hex(hash.digest());
    }

    static boolean regular(Path path) { return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS); }

    static Path resolve(Path base, String relative) throws IOException {
        validateName(relative);
        Path path = base;
        if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in profile path " + base.getFileName());
        for (String part : relative.split("/")) {
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in profile path " + relative);
        }
        return path;
    }

    private static void validateName(String name) throws IOException {
        if (name.isBlank() || name.contains("\\") || name.contains(":") || name.indexOf('\0') != -1)
            throw new IOException("Invalid relative path");
        for (String part : name.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals(".."))
            throw new IOException("Invalid relative path: " + name);
    }

    static String textHash(String text) { return hex(sha().digest(text.getBytes(StandardCharsets.UTF_8))); }
    private static void put(MessageDigest digest, String value) { digest.update(value.getBytes(StandardCharsets.UTF_8)); }
    private static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }
    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
}
