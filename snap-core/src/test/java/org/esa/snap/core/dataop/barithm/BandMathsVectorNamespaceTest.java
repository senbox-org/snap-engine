package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Function;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.WritableNamespace;
import org.esa.snap.core.jexp.impl.ParserImpl;
import org.esa.snap.core.jexp.impl.SymbolFactory;
import org.esa.snap.core.jexp.impl.TermDecompiler;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class BandMathsVectorNamespaceTest {


    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private BandMathsVectorManager manager;
    private MockedStatic<BandMathsVectorManager> managerProvider;


    @Before
    public void setUp() throws IOException {
        manager = new BandMathsVectorManager(temporaryFolder.getRoot().toPath().resolve("vectors.json"));
        managerProvider = mockStatic(BandMathsVectorManager.class);
        managerProvider.when(BandMathsVectorManager::getInstance).thenReturn(manager);
    }

    @After
    public void tearDown() {
        managerProvider.close();
    }


    @Test
    @STTM("SNAP-4335")
    public void savedExpressionsAreResolvedAndEvaluatedInTheProductNamespace() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1", "sqrt(B2)", "2.5", "avg(B1, B2)")));
        manager.save();
        BandMathsVectorManager loaded = new BandMathsVectorManager(temporaryFolder.getRoot().toPath().resolve("vectors.json"));
        managerProvider.when(BandMathsVectorManager::getInstance).thenReturn(loaded);

        Product product = product("first", 4, 9);
        Term vector = BandArithmetic.parseExpression("blue * 2", product);

        assertValues(vector, 8, 6, 5, 13);
        assertSame(product.getBand("B1"), BandArithmetic.getRefRasters(vector.evalV(null)[0])[0]);
        assertSame(product.getBand("B2"), BandArithmetic.getRefRasters(vector.evalV(null)[1])[0]);
    }

    @Test
    @STTM("SNAP-4335")
    public void qualifiedVectorsResolveAllReferencesAgainstTheirOwnProduct() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1", "sqrt(B2)", "PI")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        first.setRefNo(1);
        second.setRefNo(2);
        Product[] products = {first, second};

        Term vector = BandArithmetic.parseExpression("blue + $2.blue", products, 0);
        assertValues(vector, 20, 8, 2 * Math.PI);
        assertArrayEquals(new Object[]{first.getBand("B1"), second.getBand("B1")}, BandArithmetic.getRefRasters(vector.evalV(null)[0]));

        String expression = new TermDecompiler().decompile(vector.evalV(null)[1]);
        assertValues(new ParserImpl(BandArithmetic.createDefaultNamespace(products, 0), false).parse("[" + expression + "]"), 8);

        Term reversed = BandArithmetic.parseExpression("blue + $1.blue", products, 1);
        assertValues(reversed, 20, 8, 2 * Math.PI);
        assertArrayEquals(new Object[]{second.getBand("B1"), first.getBand("B1")}, BandArithmetic.getRefRasters(reversed.evalV(null)[0]));
    }

    @Test
    @STTM("SNAP-4335")
    public void doesNotUseTheDefaultProductWhenTheOtherProductLacksABand() {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product first = product("first", 4, 9);
        Product second = new Product("second", "type", 1, 1);
        second.addBand("B2", ProductData.TYPE_FLOAT32);
        first.setRefNo(1);
        second.setRefNo(2);

        assertThrows(ParseException.class, () -> BandArithmetic.parseExpression("$2.blue", new Product[]{first, second}, 0));
        assertDoesNotThrowScalar("B1 + 1", first);
    }

    @Test
    @STTM("SNAP-4335")
    public void savedComponentsCanReferenceExplicitProducts() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("$1.B1", "sqrt($2.B2)")));
        manager.add(new BandMathsVector("missing", List.of("$1.missing")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        first.setRefNo(1);
        second.setRefNo(2);
        Product[] products = {first, second};

        Term vector = BandArithmetic.parseExpression("$2.blue", products, 0);
        assertValues(vector, 4, 5);
        assertSame(first.getBand("B1"), BandArithmetic.getRefRasters(vector.evalV(null)[0])[0]);
        assertSame(second.getBand("B2"), BandArithmetic.getRefRasters(vector.evalV(null)[1])[0]);
        assertThrows(ParseException.class, () -> BandArithmetic.parseExpression("$2.missing", products, 0));

        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(products, 0);
        assertThrows(EvalException.class, () -> namespace.resolveSymbol("$2.missing").evalV((VectorEvalEnv) () -> namespace));
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesScalarNameCollisionsAndFunctionCalls() throws Exception {
        manager.add(new BandMathsVector("B1", List.of("B2")));
        manager.add(new BandMathsVector("PI", List.of("B1")));
        manager.add(new BandMathsVector("sqrt", List.of("B1")));

        Product product = product("first", 4, 9);
        Term scalar = BandArithmetic.parseExpression("B1 + PI + sqrt(B2)", product);

        assertFalse(scalar.isV());
        setRasterData(scalar);
        assertEquals(7 + Math.PI, scalar.evalD(new RasterDataEvalEnv(0, 0, 1, 1)), 1.0e-12);
        assertValues(BandArithmetic.parseExpression("sqrt + sqrt(B2)", product), 7);
    }

    @Test
    @STTM("SNAP-4335")
    public void oldNamespacesKeepTheirSnapshotAndNewNamespacesSeeUpdates() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product product = product("first", 4, 9);
        WritableNamespace oldNamespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        manager.update(new BandMathsVector("blue", List.of("B2")));

        assertValues(new ParserImpl(oldNamespace, false).parse("blue"), 4);
        assertValues(BandArithmetic.parseExpression("blue", product), 9);
        manager.remove("blue");
        assertThrows(ParseException.class, () -> BandArithmetic.parseExpression("blue", product));
        assertValues(new ParserImpl(oldNamespace, false).parse("blue"), 4);
    }

    @Test
    @STTM("SNAP-4335")
    public void invalidOrNestedDefinitionsFailOnUseWithoutAffectingScalarExpressions() throws Exception {
        manager.add(new BandMathsVector("missing", List.of("unknown_band")));
        manager.add(new BandMathsVector("literal", List.of("[B1, B2]")));
        manager.add(new BandMathsVector("recursive", List.of("recursive")));
        manager.add(new BandMathsVector("assignment", List.of("var(\"x\", 1) = 2")));
        Product product = product("first", 4, 9);

        for (String name : List.of("missing", "literal", "recursive", "assignment")) {
            assertThrows(name, ParseException.class, () -> BandArithmetic.parseExpression(name, product));
        }
        assertDoesNotThrowScalar("B1 + 1", product);
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorSymbolEvaluationUsesTheSuppliedNamespace() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("sqrt(B2)", "2.5")));
        Product product = product("first", 4, 9);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        Symbol symbol = namespace.resolveSymbol("blue");

        assertNotNull(symbol);
        assertThrows(EvalException.class, () -> symbol.evalV(null));
        assertThrows(EvalException.class, () -> symbol.evalV((VectorEvalEnv) () -> null));

        Term[] components = new Term.Ref(symbol).evalV((VectorEvalEnv) () -> namespace);
        assertEquals(2, components.length);
        assertSame(product.getBand("B2"), BandArithmetic.getRefRasters(components[0])[0]);
        setRasterData(components[0]);
        assertEquals(3.0, components[0].evalD(new RasterDataEvalEnv(0, 0, 1, 1)), 0.0);
        assertEquals(2.5, components[1].evalD(null), 0.0);
    }

    @Test
    @STTM("SNAP-4335")
    public void directVectorEvaluationResolvesAgainstTheSuppliedProduct() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        WritableNamespace firstNamespace = BandArithmetic.createDefaultNamespace(new Product[]{first}, 0);
        WritableNamespace secondNamespace = BandArithmetic.createDefaultNamespace(new Product[]{second}, 0);

        Term component = firstNamespace.resolveSymbol("blue").evalV((VectorEvalEnv) () -> secondNamespace)[0];
        assertSame(second.getBand("B1"), BandArithmetic.getRefRasters(component)[0]);
        setRasterData(component);
        assertEquals(16.0, component.evalD(new RasterDataEvalEnv(0, 0, 1, 1)), 0.0);
    }

    @Test
    @STTM("SNAP-4335")
    public void directVectorEvaluationRejectsMissingSymbolsInTheSelectedProduct() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product first = product("first", 4, 9);
        Product second = new Product("second", "type", 1, 1);
        second.addBand("B2", ProductData.TYPE_FLOAT32);
        first.setRefNo(1);
        second.setRefNo(2);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{first, second}, 0);

        Symbol vector = namespace.resolveSymbol("$2.blue");
        assertNotNull(vector);
        assertThrows(EvalException.class, () -> vector.evalV((VectorEvalEnv) () -> namespace));
    }

    @Test
    @STTM("SNAP-4335")
    public void respectsExtraNamespaceSymbolsAndLocalVariableShadowing() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("gain * B1", "var(\"B1\", 3.0) + B1")));
        Product product = product("first", 4, 9);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        namespace.registerSymbol(SymbolFactory.createConstant("gain", 2.0));

        assertValues(new ParserImpl(namespace, false).parse("blue"), 8, 6);
    }

    @Test
    @STTM("SNAP-4335")
    public void savedComponentsCanReferenceVariablesDeclaredInTheOuterExpression() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("gain * B1")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        first.setRefNo(1);
        second.setRefNo(2);

        assertValues(BandArithmetic.parseExpression("var(\"gain\", 2.0) + blue", first), 10);
        assertValues(BandArithmetic.parseExpression("var(\"gain\", 2.0) + $2.blue", new Product[]{first, second}, 0), 34);
    }

    @Test
    @STTM("SNAP-4335")
    public void savedConditionCanUseABooleanVariableFromTheOuterExpression() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("flag ? B1 : B2")));
        Product product = product("first", 4, 9);

        assertValues(BandArithmetic.parseExpression("var(\"flag\", true) ? blue : [0.0]", product), 4);
    }

    @Test
    @STTM("SNAP-4335")
    public void localVariableInQualifiedVectorCanShadowAProductBand() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("var(\"B1\", 3.0) + B1")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        first.setRefNo(1);
        second.setRefNo(2);

        assertValues(BandArithmetic.parseExpression("$2.blue", new Product[]{first, second}, 0), 6);
    }

    @Test
    @STTM("SNAP-4335")
    public void statefulFunctionsAreNotEvaluatedWhileResolvingSavedComponents() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("sample()", "sample()")));
        Product product = product("first", 4, 9);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        Function function = mock(Function.class);
        when(function.getName()).thenReturn("sample");
        when(function.getNumArgs()).thenReturn(0);
        when(function.getRetType()).thenReturn(Term.TYPE_D);
        when(function.evalD(any(), any(Term[].class))).thenReturn(1.0, 2.0);
        namespace.registerFunction(function);

        Term vector = new ParserImpl(namespace, false).parse("blue");
        verify(function, never()).evalD(any(), any(Term[].class));
        assertValues(vector, 1, 2);
        verify(function, times(2)).evalD(any(), any(Term[].class));
    }

    @Test
    @STTM("SNAP-4335")
    public void qualifiedVectorsResolveEscapedBandNames() throws Exception {
        manager.add(new BandMathsVector("blue bands", List.of("sqrt('blue band')")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        Band firstBlue = first.addBand("blue band", ProductData.TYPE_FLOAT32);
        Band secondBlue = second.addBand("blue band", ProductData.TYPE_FLOAT32);
        firstBlue.setRasterData(ProductData.createInstance(new float[]{9}));
        secondBlue.setRasterData(ProductData.createInstance(new float[]{25}));
        first.setRefNo(1);
        second.setRefNo(2);

        Term vector = BandArithmetic.parseExpression("'blue bands' + '$2.blue bands'", new Product[]{first, second}, 0);
        assertValues(vector, 8);
        assertArrayEquals(new Object[]{firstBlue, secondBlue}, BandArithmetic.getRefRasters(vector.evalV(null)[0]));
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsVectorValuedFunctionsInsideSavedComponents() {
        manager.add(new BandMathsVector("blue", List.of("vector_result() + 1")));
        Product product = product("first", 4, 9);
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{product}, 0);
        Function function = mock(Function.class);
        when(function.getName()).thenReturn("vector_result");
        when(function.getNumArgs()).thenReturn(0);
        when(function.getRetType()).thenReturn(Term.TYPE_V);
        namespace.registerFunction(function);

        assertThrows(ParseException.class, () -> new ParserImpl(namespace, false).parse("blue"));
    }

    @Test
    @STTM("SNAP-4335")
    public void customProductPrefixesResolveExpressions() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("sqrt(B2)")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        Product[] products = {first, second};
        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(products, 0, product -> product == first ? "$source.0." : "$source.1.");

        assertValues(new ParserImpl(namespace, false).parse("$source.1.blue"), 5);
    }

    @Test
    @STTM("SNAP-4335")
    public void duplicatePrefixProvidersResolveEachProduct() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);
        ProductNamespacePrefixProvider prefix = product -> "$source." + product.getRefNo() + ".";

        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{first, second}, 0, prefix, prefix);
        assertValues(new ParserImpl(namespace, false).parse("$source.1.blue + $source.2.blue"), 20);
    }

    @Test
    @STTM("SNAP-4335")
    public void nullProductPrefixDoesNotBreakTheDefaultNamespace() throws Exception {
        manager.add(new BandMathsVector("blue", List.of("B1")));
        Product first = product("first", 4, 9);
        Product second = product("second", 16, 25);

        WritableNamespace namespace = BandArithmetic.createDefaultNamespace(new Product[]{first, second}, 0, product -> null);
        assertValues(new ParserImpl(namespace, false).parse("blue"), 4);
    }

    @Test
    @STTM("SNAP-4335")
    public void inaccessibleVectorStorageDoesNotBreakScalarExpressions() throws Exception {
        managerProvider.when(BandMathsVectorManager::getInstance).thenThrow(new IOException("unreadable"));
        Product product = product("first", 4, 9);

        assertDoesNotThrowScalar("B1 + 1", product);
        assertThrows(ParseException.class, () -> BandArithmetic.parseExpression("blue", product));
    }

    private static Product product(String name, float first, float second) {
        Product product = new Product(name, "type", 1, 1);
        Band b1 = product.addBand("B1", ProductData.TYPE_FLOAT32);
        Band b2 = product.addBand("B2", ProductData.TYPE_FLOAT32);
        b1.setRasterData(ProductData.createInstance(new float[]{first}));
        b2.setRasterData(ProductData.createInstance(new float[]{second}));
        return product;
    }

    private static void setRasterData(Term term) {
        for (RasterDataSymbol symbol : BandArithmetic.getRefRasterDataSymbols(term)) {
            symbol.setData(symbol.getRaster().getRasterData());
        }
    }

    private static void assertValues(Term term, double... expected) {
        assertTrue(term.isV());
        Term[] components = term.evalV(null);
        assertEquals(expected.length, components.length);

        for (int i = 0; i < components.length; i++) {
            setRasterData(components[i]);
            assertEquals(expected[i], components[i].evalD(new RasterDataEvalEnv(0, 0, 1, 1)), 1.0e-12);
        }
    }

    private static void assertDoesNotThrowScalar(String expression, Product product) {
        try {
            assertFalse(BandArithmetic.parseExpression(expression, product).isV());
        } catch (ParseException e) {
            fail(e.getMessage());
        }
    }
}
