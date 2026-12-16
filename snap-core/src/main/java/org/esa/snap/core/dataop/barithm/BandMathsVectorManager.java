package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.util.SystemUtils;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;


/**
 * Manages user-wide vector definitions independently of any product.
 */
public final class BandMathsVectorManager {


    private static final String CONFIG_FILE_NAME = "user_band_maths_vectors.json";
    private static final long FORMAT_VERSION = 1;
    private static BandMathsVectorManager instance;

    private final Path file;
    private final Map<String, BandMathsVector> vectors = new LinkedHashMap<>();


    /**
     * Returns the shared manager backed by SNAP's user configuration directory.
     */
    public static synchronized BandMathsVectorManager getInstance() throws IOException {
        if (instance == null) {
            Path configDir = SystemUtils.getApplicationDataDir().toPath().resolve("config");
            instance = new BandMathsVectorManager(configDir.resolve(CONFIG_FILE_NAME));
        }
        return instance;
    }

    /**
     * Opens the given file; a missing file is treated as an empty collection.
     */
    BandMathsVectorManager(Path file) throws IOException {
        this.file = Objects.requireNonNull(file, "file");
        reload();
    }

    public synchronized List<BandMathsVector> getAll() {
        return List.copyOf(vectors.values());
    }

    public synchronized BandMathsVector get(String name) {
        return vectors.get(name);
    }

    public synchronized void add(BandMathsVector vector) {
        Objects.requireNonNull(vector, "vector");
        if (vectors.containsKey(vector.getName())) {
            throw new IllegalArgumentException("Vector already exists: " + vector.getName());
        }
        vectors.put(vector.getName(), vector);
    }

    public synchronized void update(BandMathsVector vector) {
        Objects.requireNonNull(vector, "vector");
        update(vector.getName(), vector);
    }

    public synchronized void update(String existingName, BandMathsVector vector) {
        Objects.requireNonNull(vector, "vector");
        if (!vectors.containsKey(existingName)) {
            throw new IllegalArgumentException("Vector does not exist: " + existingName);
        }

        if (existingName.equals(vector.getName())) {
            vectors.put(existingName, vector);
            return;
        }

        if (vectors.containsKey(vector.getName())) {
            throw new IllegalArgumentException("Vector already exists: " + vector.getName());
        }

        Map<String, BandMathsVector> updated = new LinkedHashMap<>();
        for (Map.Entry<String, BandMathsVector> entry : vectors.entrySet()) {
            if (entry.getKey().equals(existingName)) {
                updated.put(vector.getName(), vector);
            } else {
                updated.put(entry.getKey(), entry.getValue());
            }
        }
        vectors.clear();
        vectors.putAll(updated);
    }

    public synchronized boolean remove(String name) {
        return vectors.remove(name) != null;
    }

    /**
     * Replaces the in-memory definitions only after the complete file was read successfully.
     */
    public synchronized void reload() throws IOException {
        Map<String, BandMathsVector> loaded = read();
        vectors.clear();
        vectors.putAll(loaded);
    }

    @SuppressWarnings("unchecked")
    public synchronized void save() throws IOException {
        JSONObject root = new JSONObject();
        root.put("version", FORMAT_VERSION);
        JSONArray definitions = new JSONArray();

        for (BandMathsVector vector : vectors.values()) {
            JSONObject definition = new JSONObject();
            definition.put("name", vector.getName());
            JSONArray components = new JSONArray();
            components.addAll(vector.getComponents());
            definition.put("components", components);
            definitions.add(definition);
        }
        root.put("vectors", definitions);

        Path target = file.toAbsolutePath();
        Path directory = target.getParent();
        Files.createDirectories(directory);
        Path temporaryFile = Files.createTempFile(directory, "band-maths-vectors-", ".tmp");

        try {
            Files.writeString(temporaryFile, root.toJSONString(), StandardCharsets.UTF_8);
            try {
                Files.move(temporaryFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    private Map<String, BandMathsVector> read() throws IOException {
        Map<String, BandMathsVector> loaded = new LinkedHashMap<>();
        if (Files.notExists(file)) {
            return loaded;
        }

        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object document = new JSONParser().parse(reader);

            if (!(document instanceof JSONObject)) {
                throw new IOException("Expected a vector configuration object");
            }

            JSONObject root = (JSONObject) document;
            if (!(root.get("version") instanceof Long) || ((Long) root.get("version")) != FORMAT_VERSION) {
                throw new IOException("Unsupported or missing vector configuration version");
            }

            if (!(root.get("vectors") instanceof JSONArray)) {
                throw new IOException("Missing vector definitions");
            }

            for (Object entry : (JSONArray) root.get("vectors")) {
                if (!(entry instanceof JSONObject)) {
                    throw new IOException("Invalid vector definition");
                }

                JSONObject definition = (JSONObject) entry;
                if (!(definition.get("name") instanceof String) || !(definition.get("components") instanceof JSONArray)) {
                    throw new IOException("Invalid vector name or components");
                }

                List<String> components = new ArrayList<>();
                for (Object component : (JSONArray) definition.get("components")) {
                    if (!(component instanceof String)) {
                        throw new IOException("Vector components must be strings");
                    }
                    components.add((String) component);
                }

                BandMathsVector vector = new BandMathsVector((String) definition.get("name"), components);
                if (loaded.putIfAbsent(vector.getName(), vector) != null) {
                    throw new IOException("Duplicate vector name: " + vector.getName());
                }
            }
        } catch (ParseException | IllegalArgumentException e) {
            throw new IOException("Invalid vector configuration: " + file, e);
        }
        return loaded;
    }
}
