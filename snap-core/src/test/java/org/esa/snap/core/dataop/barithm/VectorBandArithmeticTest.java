package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataio.dimap.DimapProductReader;
import org.esa.snap.core.dataio.dimap.DimapProductReaderPlugIn;
import org.esa.snap.core.dataio.dimap.DimapProductWriter;
import org.esa.snap.core.dataio.dimap.DimapProductWriterPlugIn;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.Term.VectorTerm;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.WritableNamespace;
import org.esa.snap.core.jexp.impl.ParserImpl;
import org.esa.snap.core.jexp.impl.NamespaceImpl;
import org.esa.snap.core.jexp.impl.SymbolFactory;
import org.esa.snap.core.jexp.impl.TermDecompiler;
import org.esa.snap.core.jexp.impl.VectorNodeSymbol;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.awt.Color;
import java.util.IdentityHashMap;
import java.util.Map;

import static org.junit.Assert.*;


public class VectorBandArithmeticTest {


    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();



    @Test
    @STTM("SNAP-4335")
    public void checksRasterSizesPerScalarComponent() throws ParseException {
        Product product = new Product("source", "type", 2, 2);
        product.addBand("B1", ProductData.TYPE_FLOAT32);
        product.addBand(new Band("small", ProductData.TYPE_FLOAT32, 1, 1));

        Term vector = BandArithmetic.parseExpression("[B1, small]", product);

        assertTrue(vector.isV());
        assertEquals(2, BandArithmetic.getRefRasters(vector).length);
        assertThrows(ParseException.class, () -> BandArithmetic.parseExpression("[B1 + small, B1]", product));
        assertTrue(BandArithmetic.parseExpression("avg([B1, small])", product).isV());
    }

    @Test
    @STTM("SNAP-4335")
    public void namedVectorsResolveToRealBandReferences() throws ParseException {
        Product product = new Product("source", "type", 2, 2);
        Band first = product.addBand("B1", ProductData.TYPE_FLOAT32);
        Band second = product.addBand("blue band", ProductData.TYPE_FLOAT32);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        namespace.registerSymbol(new VectorNodeSymbol("blue", new String[]{"B1", "'blue band'"}));

        VectorTerm vector = (VectorTerm) new ParserImpl(namespace).parse("blue + 1");

        assertSame(first, BandArithmetic.getRefRasters(vector.getComponents().get(0))[0]);
        assertSame(second, BandArithmetic.getRefRasters(vector.getComponents().get(1))[0]);
        assertSame(first, BandArithmetic.getRefRasters(vector.evalV(null)[0])[0]);
        assertSame(second, BandArithmetic.getRefRasters(vector.evalV(null)[1])[0]);

    }

    @Test
    @STTM("SNAP-4335")
    public void decompiledVectorComponentsResolveTheSameBands() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Band first = product.addBand("blue band", ProductData.TYPE_FLOAT32);
        Band second = product.addBand("band's value", ProductData.TYPE_FLOAT32);
        Term.VectorTerm vector = (Term.VectorTerm) BandArithmetic.parseExpression("['blue band', 'band''s value'] * 2", product);
        TermDecompiler decompiler = new TermDecompiler();

        Term firstRestored = BandArithmetic.parseExpression(decompiler.decompile(vector.evalV(null)[0]), product);
        Term secondRestored = BandArithmetic.parseExpression(decompiler.decompile(vector.evalV(null)[1]), product);

        assertSame(first, BandArithmetic.getRefRasters(firstRestored)[0]);
        assertSame(second, BandArithmetic.getRefRasters(secondRestored)[0]);
    }

    @Test
    @STTM("SNAP-4335")
    public void directVectorReferenceResolvesBandsPerProductAndEvaluatesPixels() {
        Product firstProduct = new Product("first", "type", 2, 1);
        Band firstBand = firstProduct.addBand("B1", ProductData.TYPE_FLOAT32);
        Product secondProduct = new Product("second", "type", 2, 1);
        Band secondBand = secondProduct.addBand("B1", ProductData.TYPE_FLOAT32);

        WritableNamespace firstNamespace = BandArithmetic.createDefaultNamespace(new Product[]{firstProduct}, 0);
        WritableNamespace secondNamespace = BandArithmetic.createDefaultNamespace(new Product[]{secondProduct}, 0);
        Term reference = new Term.Ref(new VectorNodeSymbol("v", new String[]{"B1"}));

        Term first = reference.evalV((VectorEvalEnv) () -> firstNamespace)[0];
        Term second = reference.evalV((VectorEvalEnv) () -> secondNamespace)[0];
        assertSame(firstBand, BandArithmetic.getRefRasters(first)[0]);
        assertSame(secondBand, BandArithmetic.getRefRasters(second)[0]);

        BandArithmetic.getRefRasterDataSymbols(first)[0].setData(new float[]{1, 3});
        BandArithmetic.getRefRasterDataSymbols(second)[0].setData(new float[]{2, 4});
        RasterDataEvalEnv pixels = new RasterDataEvalEnv(0, 0, 2, 1);
        pixels.setElemIndex(1);
        assertEquals(3.0, first.evalD(pixels), 0.0);
        assertEquals(4.0, second.evalD(pixels), 0.0);
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorEvaluationUsesTheCurrentPixelForEachComponent() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        product.addBand("B1", ProductData.TYPE_FLOAT32);
        product.addBand("B2", ProductData.TYPE_FLOAT32);

        Term vector = BandArithmetic.parseExpression("[B1, B2] * 2", product);

        for (RasterDataSymbol symbol : BandArithmetic.getRefRasterDataSymbols(vector)) {
            symbol.setData(symbol.getRaster().getName().equals("B1") ? new float[]{1, 3} : new float[]{2, 4});
        }

        RasterDataEvalEnv env = new RasterDataEvalEnv(0, 0, 2, 1);
        Term[] components = vector.evalV(env);
        env.setElemIndex(0);
        assertEquals(2.0, components[0].evalD(env), 0.0);
        assertEquals(4.0, components[1].evalD(env), 0.0);
        env.setElemIndex(1);
        assertEquals(6.0, components[0].evalD(env), 0.0);
        assertEquals(8.0, components[1].evalD(env), 0.0);
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorExpressionsResolveQualifiedAndEscapedReferences() throws ParseException {
        Product first = new Product("first", "type", 2, 1);
        first.addBand("B1", ProductData.TYPE_FLOAT32);
        Product second = new Product("second", "type", 2, 1);
        Band other = second.addBand("blue band", ProductData.TYPE_FLOAT32);
        first.setRefNo(1);
        second.setRefNo(2);
        Product[] products = {first, second};

        VectorTerm vector = (VectorTerm) BandArithmetic.parseExpression("[B1, '$2.blue band'] + 1", products, 0);
        assertSame(other, BandArithmetic.getRefRasters(vector.getComponents().get(1))[0]);
    }

    @Test
    @STTM("SNAP-4335")
    public void scalarComponentsCreateIndependentVirtualBandImages() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Band first = product.addBand("B1", ProductData.TYPE_FLOAT32);
        Band second = product.addBand("B2", ProductData.TYPE_FLOAT32);
        first.setRasterData(ProductData.createInstance(new float[]{1, 4}));
        second.setRasterData(ProductData.createInstance(new float[]{3, 8}));

        VectorTerm vector = (VectorTerm) BandArithmetic.parseExpression("[B1, B2] * 2", product);

        for (int i = 0; i < vector.getComponents().size(); i++) {
            String expression = new TermDecompiler().decompile(vector.getComponents().get(i));
            assertFalse(expression.contains("__snap_v_"));

            VirtualBand band = new VirtualBand("result_" + i, ProductData.TYPE_FLOAT32, 2, 1, expression);
            product.addBand(band);
            assertEquals(i == 0 ? 2.0 : 6.0, band.getSourceImage().getData().getSampleDouble(0, 0, 0), 0.0);
            assertEquals(i == 0 ? 8.0 : 16.0, band.getSourceImage().getData().getSampleDouble(1, 0, 0), 0.0);
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void scalarComponentsSurviveDimapSaveAndReload() throws ParseException, IOException {
        Product source = new Product("source", "type", 2, 1);
        VectorTerm vector = (VectorTerm) BandArithmetic.parseExpression("[1, 3] + 2", source);

        for (int i = 0; i < vector.getComponents().size(); i++) {
            String expression = new TermDecompiler().decompile(vector.getComponents().get(i));
            source.addBand(new VirtualBand("result_" + i, ProductData.TYPE_FLOAT32, 2, 1, expression));
        }

        File header = new File(temporaryFolder.getRoot(), "vector-result.dim");
        DimapProductWriter writer = new DimapProductWriter(new DimapProductWriterPlugIn());
        DimapProductReader reader = new DimapProductReader(new DimapProductReaderPlugIn());
        Product restored = null;

        try {
            writer.writeProductNodes(source, header);
            writer.close();
            restored = reader.readProductNodes(header, null);

            assertEquals(3.0, restored.getBand("result_0").getSourceImage().getData().getSampleDouble(0, 0, 0), 0.0);
            assertEquals(5.0, restored.getBand("result_1").getSourceImage().getData().getSampleDouble(0, 0, 0), 0.0);
        } finally {
            if (restored != null) {
                restored.dispose();
            }

            reader.close();
            writer.close();
            source.dispose();
        }
    }


    @Test
    @STTM("SNAP-4335")
    public void namedVectorsAndScalarFunctionSurviveRoundTrip() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(product, samples, "B1", 2, 4);
        addBand(product, samples, "B2", 6, 8);
        addBand(product, samples, "U1", 1, 2);
        addBand(product, samples, "U2", 3, 4);

        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        namespace.registerSymbol(new VectorNodeSymbol("blue_bands", new String[]{"B1", "B2"}));
        namespace.registerSymbol(new VectorNodeSymbol("blue_unc", new String[]{"U1", "U2"}));
        namespace.registerSymbol(SymbolFactory.createConstant("LAT", 1.0));

        String expression = "blue_bands * atan(LAT) + sqrt(blue_unc * blue_unc)";
        Term original = new ParserImpl(namespace, false).parse(expression);

        double angle = Math.atan(1.0);
        assertRoundTrip(expression, original, namespace, samples, new double[][]{
                {2 * angle + 1, 4 * angle + 2},
                {6 * angle + 3, 8 * angle + 4}
        });
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorArgumentsAndLiteralExpressionsSurviveRoundTrip() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(product, samples, "B1", 1, 4);
        addBand(product, samples, "B2", 2, 5);
        addBand(product, samples, "B3", 4, 9);
        addBand(product, samples, "B4", 6, 8);

        String expression = "avg([B1, B2], [B3, B4]) + [sqrt(B3), B4 * 2]";

        assertRoundTrip(expression, BandArithmetic.parseExpression(expression, product),
                BandArithmetic.createDefaultNamespace(new Product[]{product}, 0), samples,
                new double[][]{{4.5, 9.5}, {16.0, 22.5}});
    }

    @Test
    @STTM("SNAP-4335")
    public void conditionMaskAndQualifiedBandNamesSurviveRoundTrip() throws ParseException {
        Product first = new Product("first", "type", 3, 1);
        Product second = new Product("second", "type", 3, 1);
        first.setRefNo(1);
        second.setRefNo(2);

        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(first, samples, "blue band", 1, -1, 1);
        addBand(second, samples, "blue band", 2, 2, 2);
        addBand(first, samples, "B1", 8, 10, 12);
        addBand(first, samples, "B2", 6, 4, 8);
        RasterDataNode cloud = first.addMask("cloud", "B1 > 0", "", Color.RED, 0.5);
        samples.put(cloud, new float[]{0, 0, 1});
        Product[] products = {first, second};

        String expression = "(['blue band', '$2.blue band'] > 0) && !cloud ? [B1, B2] / 2.0 : [0.0, 0.0]";

        assertRoundTrip(expression, BandArithmetic.parseExpression(expression, products, 0),
                BandArithmetic.createDefaultNamespace(products, 0), samples,
                new double[][]{{4.0, 0.0, 0.0}, {3.0, 2.0, 0.0}});
    }

    @Test
    @STTM("SNAP-4335")
    public void localVariableWithBoundsSurvivesRoundTrip() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(product, samples, "B1", 1, 2);
        addBand(product, samples, "B2", 3, 4);

        String expression = "var(\"scale\", 2.0, 0.0, 10.0, 0.5) * [B1, B2] + scale";

        assertRoundTrip(expression, BandArithmetic.parseExpression(expression, product),
                BandArithmetic.createDefaultNamespace(new Product[]{product}, 0), samples,
                new double[][]{{4.0, 6.0}, {8.0, 10.0}});
    }

    @Test
    @STTM("SNAP-4335")
    public void scalarComponentsWithLocalVariablesCreateVirtualBandImages() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Band first = product.addBand("B1", ProductData.TYPE_FLOAT32);
        Band second = product.addBand("B2", ProductData.TYPE_FLOAT32);
        first.setRasterData(ProductData.createInstance(new float[]{1, 2}));
        second.setRasterData(ProductData.createInstance(new float[]{3, 4}));
        String expression = "var(\"scale\", 2.0, 0.0, 10.0, 0.5) * [B1, B2] + scale";
        Term[] components = BandArithmetic.parseExpression(expression, product).evalV(null);
        double[][] expected = {{4.0, 6.0}, {8.0, 10.0}};

        for (int i = 0; i < components.length; i++) {
            String scalarExpression = new TermDecompiler().decompile(components[i]);
            VirtualBand band = new VirtualBand("result_" + i, ProductData.TYPE_FLOAT32, 2, 1, scalarExpression);
            product.addBand(band);
            for (int x = 0; x < expected[i].length; x++) {
                assertEquals(scalarExpression, expected[i][x], band.getSourceImage().getData().getSampleDouble(x, 0, 0), 0.0);
            }
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void floatingPointGroupingSurvivesRoundTrip() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(product, samples, "B1", 1, 4);
        addBand(product, samples, "B2", 2, 8);

        String expression = "1.0e16 + (-1.0e16 + [B1, B2])";

        assertRoundTrip(expression, BandArithmetic.parseExpression(expression, product),
                BandArithmetic.createDefaultNamespace(new Product[]{product}, 0), samples,
                new double[][]{{0.0, 4.0}, {2.0, 8.0}});
    }

    @Test
    @STTM("SNAP-4335")
    public void singleComponentVectorSurvivesRoundTrip() throws ParseException {
        Product product = new Product("source", "type", 2, 1);
        Map<RasterDataNode, float[]> samples = new IdentityHashMap<>();
        addBand(product, samples, "B1", 2, 5);
        String expression = "[B1] + 1.0";

        assertRoundTrip(expression, BandArithmetic.parseExpression(expression, product),
                BandArithmetic.createDefaultNamespace(new Product[]{product}, 0), samples,
                new double[][]{{3.0, 6.0}});
    }


    private static void addBand(Product product, Map<RasterDataNode, float[]> samples, String name, float... values) {
        Band band = product.addBand(name, ProductData.TYPE_FLOAT32);
        samples.put(band, values);
    }

    private static void assertRoundTrip(String expression, Term original, Namespace namespace, Map<RasterDataNode, float[]> samples, double[][] expected) throws ParseException {
        assertTrue(expression, original.isV());
        Term[] components = original.evalV(null);
        assertEquals(expression, expected.length, components.length);
        TermDecompiler decompiler = new TermDecompiler();

        for (int i = 0; i < components.length; i++) {
            String scalarExpression = decompiler.decompile(components[i]);
            Term restored = new ParserImpl(new NamespaceImpl(namespace), false).parse(scalarExpression);

            assertFalse(scalarExpression, restored.isV());
            assertArrayEquals(scalarExpression, BandArithmetic.getRefRasters(components[i]), BandArithmetic.getRefRasters(restored));

            assertPixelValues(expression, components[i], samples, expected[i]);
            assertPixelValues(scalarExpression, restored, samples, expected[i]);
        }
    }

    private static void assertPixelValues(String expression, Term term, Map<RasterDataNode, float[]> samples, double[] expected) {
        for (RasterDataSymbol symbol : BandArithmetic.getRefRasterDataSymbols(term)) {
            float[] data = samples.get(symbol.getRaster());
            assertNotNull("Missing test data for " + symbol.getName(), data);
            symbol.setData(data);
        }

        RasterDataEvalEnv env = new RasterDataEvalEnv(0, 0, expected.length, 1);
        for (int i = 0; i < expected.length; i++) {
            env.setElemIndex(i);
            assertEquals(expression + " at pixel " + i, expected[i], term.evalD(env), 1.0e-10);
        }
    }
}
