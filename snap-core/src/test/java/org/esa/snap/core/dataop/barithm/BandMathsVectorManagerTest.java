package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;


public class BandMathsVectorManagerTest {


    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();


    @Test
    @STTM("SNAP-4335")
    public void startsEmptyWithoutCreatingAFile() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("config").resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);

        assertTrue(manager.getAll().isEmpty());
        assertNull(manager.get("missing"));
        assertFalse(Files.exists(file));
    }

    @Test
    @STTM("SNAP-4335")
    public void savesAndReloadsOrderedExpressionsWithoutAProduct() throws Exception {
        Path file = temporaryFolder.getRoot().toPath().resolve("config").resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("blau & grün", List.of("'blau band'", "sqrt(B2) + 1", "42.0", "var(\"x\", 1) + x")));
        manager.add(new BandMathsVector("unc", List.of("avg(U1, U2)", "U3 * U3")));
        manager.save();

        JSONObject document = (JSONObject) new JSONParser().parse(Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, document.size());
        assertTrue(document.containsKey("vectors"));

        BandMathsVectorManager reloaded = new BandMathsVectorManager(file);

        assertEquals(2, reloaded.getAll().size());
        assertEquals("blau & grün", reloaded.getAll().get(0).getName());
        assertEquals(List.of("'blau band'", "sqrt(B2) + 1", "42.0", "var(\"x\", 1) + x"), reloaded.get("blau & grün").getComponents());
        assertEquals(List.of("avg(U1, U2)", "U3 * U3"), reloaded.get("unc").getComponents());
    }

    @Test
    @STTM("SNAP-4335")
    public void savedExpressionsCanBeEvaluatedInDifferentProducts() throws IOException, ParseException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("v", List.of("B1", "sqrt(B2)", "2.5", "avg(B1, B2)")));
        manager.save();

        BandMathsVector vector = new BandMathsVectorManager(file).get("v");

        assertExpressionsForProduct(vector, 4, 9, new double[]{4.0, 3.0, 2.5, 6.5});
        assertExpressionsForProduct(vector, 16, 25, new double[]{16.0, 5.0, 2.5, 20.5});
    }

    @Test
    @STTM("SNAP-4335")
    public void addsUpdatesAndRemovesVectorsWithoutChangingOtherEntries() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("v", List.of("B1", "B2")));
        manager.add(new BandMathsVector("other", List.of("5")));
        assertThrows(IllegalArgumentException.class, () -> manager.add(new BandMathsVector("v", List.of("B3"))));
        assertThrows(IllegalArgumentException.class, () -> manager.update(new BandMathsVector("missing", List.of("B3"))));

        manager.update(new BandMathsVector("v", List.of("B2", "B1")));
        assertEquals(List.of("B2", "B1"), manager.get("v").getComponents());
        assertEquals("v", manager.getAll().get(0).getName());
        assertTrue(manager.remove("other"));
        assertFalse(manager.remove("other"));
        manager.save();

        BandMathsVectorManager reloaded = new BandMathsVectorManager(file);
        assertEquals(1, reloaded.getAll().size());
        assertEquals(List.of("B2", "B1"), reloaded.get("v").getComponents());
        assertNull(reloaded.get("other"));
        assertThrows(UnsupportedOperationException.class, () -> reloaded.getAll().clear());
    }

    @Test
    @STTM("SNAP-4335")
    public void renamesAndUpdatesWithoutOverwritingAnotherVector() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("blue", List.of("B1")));
        manager.add(new BandMathsVector("other", List.of("B2")));

        assertThrows(IllegalArgumentException.class, () -> manager.update("blue", new BandMathsVector("other", List.of("B3"))));
        assertEquals(List.of("B1"), manager.get("blue").getComponents());

        manager.update("blue", new BandMathsVector("renamed", List.of("sqrt(B1)")));
        assertNull(manager.get("blue"));
        assertEquals("renamed", manager.getAll().get(0).getName());
        assertEquals("other", manager.getAll().get(1).getName());

        manager.save();
        assertEquals(List.of("sqrt(B1)"), new BandMathsVectorManager(file).get("renamed").getComponents());
    }

    @Test
    @STTM("SNAP-4335")
    public void refusesMalformedFilesWithoutOverwritingThem() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        for (String content : List.of("not json", "[]", "{}", "{\"vectors\":{}}",
                "{\"vectors\":[null]}",
                "{\"vectors\":[{\"name\":null,\"components\":[\"B1\"]}]}",
                "{\"vectors\":[{\"name\":\"v\",\"components\":\"B1\"}]}",
                "{\"vectors\":[{\"name\":\"v\",\"components\":[]}]}",
                "{\"vectors\":[{\"name\":\"v\",\"components\":[3]}]}",
                "{\"vectors\":[{\"name\":\"v\",\"components\":[\"B1\"]},{\"name\":\"v\",\"components\":[\"B2\"]}]}")) {
            Files.writeString(file, content, StandardCharsets.UTF_8);

            assertThrows(content, IOException.class, () -> new BandMathsVectorManager(file));
            assertEquals(content, Files.readString(file, StandardCharsets.UTF_8));
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void failedReloadKeepsCurrentDefinitions() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("v", List.of("B1")));
        manager.save();
        Files.writeString(file, "broken", StandardCharsets.UTF_8);

        assertThrows(IOException.class, manager::reload);
        assertEquals(List.of("B1"), manager.get("v").getComponents());
    }

    @Test
    @STTM("SNAP-4335")
    public void reloadObservesSavedChangesAndSavingAnEmptyCollectionRemovesOldEntries() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager first = new BandMathsVectorManager(file);
        first.add(new BandMathsVector("v", List.of("B1")));
        first.save();
        BandMathsVectorManager second = new BandMathsVectorManager(file);
        second.update(new BandMathsVector("v", List.of("B2")));
        second.save();

        first.reload();
        assertEquals(List.of("B2"), first.get("v").getComponents());
        first.remove("v");
        first.save();
        assertTrue(new BandMathsVectorManager(file).getAll().isEmpty());
    }

    @Test
    @STTM("SNAP-4335")
    public void failedSaveDoesNotRemoveTheExistingDestination() throws IOException {
        Path file = temporaryFolder.getRoot().toPath().resolve("vectors.json");
        BandMathsVectorManager manager = new BandMathsVectorManager(file);
        manager.add(new BandMathsVector("v", List.of("B1")));
        Files.createDirectory(file);

        assertThrows(IOException.class, manager::save);
        assertTrue(Files.isDirectory(file));
        assertEquals(List.of("B1"), manager.get("v").getComponents());
    }

    private static void assertExpressionsForProduct(BandMathsVector vector, float first, float second, double[] expected) throws ParseException {
        Product product = new Product("source", "type", 1, 1);
        product.addBand("B1", ProductData.TYPE_FLOAT32);
        product.addBand("B2", ProductData.TYPE_FLOAT32);
        String expression = "[" + String.join(", ", vector.getComponents()) + "]";

        Term parsed = BandArithmetic.parseExpression(expression, product);
        Term[] components = parsed.evalV(null);

        assertEquals(expected.length, components.length);

        for (int i = 0; i < components.length; i++) {
            for (RasterDataSymbol symbol : BandArithmetic.getRefRasterDataSymbols(components[i])) {
                symbol.setData(new float[]{symbol.getRaster().getName().equals("B1") ? first : second});
            }

            RasterDataEvalEnv env = new RasterDataEvalEnv(0, 0, 1, 1);
            assertEquals(expected[i], components[i].evalD(env), 1.0e-12);
        }
    }
}
