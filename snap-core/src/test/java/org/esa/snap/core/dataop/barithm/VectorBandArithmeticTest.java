package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataio.dimap.DimapProductReader;
import org.esa.snap.core.dataio.dimap.DimapProductReaderPlugIn;
import org.esa.snap.core.dataio.dimap.DimapProductWriter;
import org.esa.snap.core.dataio.dimap.DimapProductWriterPlugIn;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.Term.VectorTerm;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.WritableNamespace;
import org.esa.snap.core.jexp.impl.ParserImpl;
import org.esa.snap.core.jexp.impl.TermDecompiler;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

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
}
