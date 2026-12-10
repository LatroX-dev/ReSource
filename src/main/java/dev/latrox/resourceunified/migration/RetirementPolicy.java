package dev.latrox.resourceunified.migration;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import net.neoforged.fml.loading.FMLPaths;

/** A pack author explicitly chooses the providers being retired before registries are populated. */
public final class RetirementPolicy {
    static final Set<String> SUPPORTED = Set.of("alltheores", "jaopca", "almostunified");

    private RetirementPolicy() {}

    private static final class Configured {
        private static final Set<String> PROVIDERS = read(FMLPaths.CONFIGDIR.get().resolve("resourceunified/retirement.json"));
    }

    public static Set<String> providers() {
        return Configured.PROVIDERS;
    }

    static Set<String> read(Path file) {
        if (Files.notExists(file)) return Set.of();
        try (var reader = new JsonReader(Files.newBufferedReader(file))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            boolean version = false;
            Set<String> providers = null;
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (key.equals("schema_version") && !version) {
                    if (reader.peek() != JsonToken.NUMBER || !reader.nextString().equals("1"))
                        throw new IOException("Expected schema_version 1");
                    version = true;
                } else if (key.equals("providers") && providers == null) {
                    providers = new TreeSet<>();
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (reader.peek() != JsonToken.STRING) throw new IOException("Expected a provider mod ID");
                        String provider = reader.nextString();
                        if (!SUPPORTED.contains(provider) || !providers.add(provider))
                            throw new IOException("Unknown or duplicate provider " + provider);
                    }
                    reader.endArray();
                } else throw new IOException("Unknown or duplicate key " + key);
            }
            reader.endObject();
            if (!version || providers == null || reader.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("Expected schema_version and providers");
            return Set.copyOf(providers);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Invalid material retirement settings in " + file + ": " + e.getMessage(), e);
        }
    }
}
