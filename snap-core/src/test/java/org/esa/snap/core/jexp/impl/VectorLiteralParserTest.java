package org.esa.snap.core.jexp.impl;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term.VectorTerm;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;


public class VectorLiteralParserTest {


    @Test
    @STTM("SNAP-4335")
    public void parsesOrderedScalarTermsUsingTheExistingParserApi() throws ParseException {
        Term parsed = new ParserImpl().parse("[1, 2 + 3, true]");
        assertTrue(parsed.isV());

        VectorTerm vector = (VectorTerm) parsed;

        assertEquals(3, vector.getComponents().size());
        assertEquals(1, vector.getComponents().get(0).evalI(null));
        assertEquals(5, vector.getComponents().get(1).evalI(null));

        assertTrue(vector.getComponents().get(2).evalB(null));
        assertTrue(new ParserImpl().parse("[1]").isV());
        assertFalse(new ParserImpl().parse("1").isV());
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorComponentsUseTheParserNamespace() throws ParseException {
        ParserImpl parser = new ParserImpl();
        VectorTerm vector = (VectorTerm) parser.parse("[var(\"x\", 1), x]");

        assertEquals(1, vector.getComponents().get(0).evalI(null));
        assertEquals(1, vector.getComponents().get(1).evalI(null));
        assertEquals(1, parser.parse("x").evalI(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsEmptyNestedAndMalformedLiterals() {
        for (String expression : new String[]{"[]", "[1,]", "[,1]", "[[1], 2]", "[1, 2", "[1, 2)", "[var()]"}) {
            assertThrows(expression, ParseException.class, () -> new ParserImpl().parse(expression));
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsUnclosedFunctionAndUnknownTokensInVectors() {
        ParseException error = assertThrows(ParseException.class, () -> new ParserImpl().parse("[sqrt(4]"));

        assertTrue(error.getMessage().contains("Unmatched '('"));
        assertThrows(ParseException.class, () -> new ParserImpl().parse("[1, @]"));
        assertThrows(ParseException.class, () -> new ParserImpl().parse("1 + @"));
    }

    @Test
    @STTM("SNAP-4335")
    public void resolvesNamedVectorsInTheExistingNamespace() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(SymbolFactory.createConstant("B1", 1.0));
        namespace.registerSymbol(SymbolFactory.createConstant("blue band", 2.0));
        String[] names = {"B1", "'blue band'"};
        VectorNodeSymbol vectorSymbol = new VectorNodeSymbol("v", names);
        namespace.registerSymbol(vectorSymbol);

        VectorTerm vector = (VectorTerm) new ParserImpl(namespace).parse("v");

        assertEquals(1.0, vector.getComponents().get(0).evalD(null), 0.0);
        assertEquals(2.0, vector.getComponents().get(1).evalD(null), 0.0);

        names[0] = "'blue band'";
        assertEquals(2.0, ((VectorTerm) new ParserImpl(namespace).parse("v")).getComponents().get(0).evalD(null), 0.0);
        assertEquals(1.0, vector.getComponents().get(0).evalD(null), 0.0);

        names[0] = "missing";
        assertThrows(ParseException.class, () -> new ParserImpl(namespace).parse("v"));
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorSymbolAndReferenceResolveComponentsInTheGivenNamespace() {
        VectorNodeSymbol symbol = new VectorNodeSymbol("v", new String[]{"B1", "'blue band'"});
        Term reference = new Term.Ref(symbol);
        DefaultNamespace first = new DefaultNamespace();
        first.registerSymbol(SymbolFactory.createConstant("B1", 1.0));
        first.registerSymbol(SymbolFactory.createConstant("blue band", 2.0));
        DefaultNamespace second = new DefaultNamespace();
        second.registerSymbol(SymbolFactory.createConstant("B1", 10.0));
        second.registerSymbol(SymbolFactory.createConstant("blue band", 20.0));

        assertTrue(reference.isV());
        Term[] firstTerms = symbol.evalV((VectorEvalEnv) () -> first);
        Term[] secondTerms = reference.evalV((VectorEvalEnv) () -> second);

        assertEquals(1.0, firstTerms[0].evalD(null), 0.0);
        assertEquals(2.0, firstTerms[1].evalD(null), 0.0);
        assertEquals(10.0, secondTerms[0].evalD(null), 0.0);
        assertEquals(20.0, secondTerms[1].evalD(null), 0.0);

        assertThrows(EvalException.class, () -> reference.evalV(null));
        assertThrows(EvalException.class, () -> reference.evalV((VectorEvalEnv) () -> null));
        assertThrows(EvalException.class, () -> reference.evalV((VectorEvalEnv) DefaultNamespace::new));
        assertThrows(EvalException.class, () -> new Term.Ref(SymbolFactory.createConstant("scalar", 1)).evalV(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void manuallyRegisteredVectorResolvesExpressionsThroughParserAndEvalV() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(SymbolFactory.createConstant("B1", 4.0));
        namespace.registerSymbol(SymbolFactory.createConstant("B2", 9.0));
        VectorNodeSymbol symbol = new VectorNodeSymbol("v", new String[]{"B1 + B2", "sqrt(B2)", "2.5"});
        namespace.registerSymbol(symbol);

        Term[] direct = new Term.Ref(symbol).evalV((VectorEvalEnv) () -> namespace);
        Term[] parsed = new ParserImpl(namespace).parse("v").evalV(null);

        double[] expected = {13.0, 3.0, 2.5};
        assertEquals(expected.length, direct.length);
        assertEquals(expected.length, parsed.length);

        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], direct[i].evalD(null), 0.0);
            assertEquals(expected[i], parsed[i].evalD(null), 0.0);
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void directVectorEvaluationRejectsInvalidAndVectorValuedComponents() {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(new VectorNodeSymbol("nested", new String[]{"B1"}));
        VectorEvalEnv env = () -> namespace;

        for (String name : new String[]{"missing", "B1 +", "nested"}) {
            VectorNodeSymbol symbol = new VectorNodeSymbol("v", new String[]{name});
            EvalException error = assertThrows(EvalException.class, () -> symbol.evalV(env));
            assertTrue(error.getCause() instanceof ParseException);
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void acceptsExpressionsAndRejectsUnresolvedOrNestedComponents() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(new VectorNodeSymbol("missingVector", new String[]{"missing"}));
        namespace.registerSymbol(new VectorNodeSymbol("expressionVector", new String[]{"1 + 2"}));
        namespace.registerSymbol(new VectorNodeSymbol("nestedVector", new String[]{"missingVector"}));

        assertEquals(3, new ParserImpl(namespace).parse("expressionVector").evalV(null)[0].evalI(null));

        for (String name : new String[]{"missingVector", "nestedVector"}) {
            assertThrows(name, ParseException.class, () -> new ParserImpl(namespace).parse(name));
        }

        assertThrows(IllegalArgumentException.class, () -> new VectorNodeSymbol("empty", new String[0]));
        assertThrows(NullPointerException.class, () -> new VectorNodeSymbol(null, new String[]{"B1"}));
        assertThrows(NullPointerException.class, () -> new VectorNodeSymbol("v", null));
        assertThrows(IllegalArgumentException.class, () -> new VectorNodeSymbol("v", new String[]{null}));
        assertThrows(IllegalArgumentException.class, () -> new VectorNodeSymbol("empty", new String[]{" "}));
        assertThrows(IllegalArgumentException.class, () -> new VectorNodeSymbol(" ", new String[]{"B1"}));
        assertThrows(ParseException.class, () -> new ParserImpl(namespace).parse("var(\"missingVector\", 1)"));
    }

    @Test
    @STTM("SNAP-4335")
    public void parserRestoresItsNamespaceAfterAnInvalidVector() throws ParseException {
        DefaultNamespace original = new DefaultNamespace();
        DefaultNamespace temporary = new DefaultNamespace();
        original.registerSymbol(SymbolFactory.createConstant("original", 5));
        ParserImpl parser = new ParserImpl(original);

        assertThrows(ParseException.class, () -> parser.parse("[missing]", temporary));
        assertSame(original, parser.getDefaultNamespace());
        assertEquals(5, parser.parse("original").evalI(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void explicitNamespaceControlsVectorExpansionAndLeavesDefaultUntouched() throws ParseException {
        DefaultNamespace original = new DefaultNamespace();
        original.registerSymbol(SymbolFactory.createConstant("B1", 1.0));
        original.registerSymbol(SymbolFactory.createConstant("B2", 2.0));
        original.registerSymbol(new VectorNodeSymbol("v", new String[]{"B1", "B2"}));

        DefaultNamespace temporary = new DefaultNamespace();
        temporary.registerSymbol(SymbolFactory.createConstant("T1", 10.0));
        temporary.registerSymbol(SymbolFactory.createConstant("T2", 20.0));
        temporary.registerSymbol(new VectorNodeSymbol("v", new String[]{"T1", "T2"}));
        ParserImpl parser = new ParserImpl(original);

        VectorTerm alternate = (VectorTerm) parser.parse("v + 1", temporary);
        assertEquals(11.0, alternate.getComponents().get(0).evalD(null), 0.0);
        assertEquals(21.0, alternate.getComponents().get(1).evalD(null), 0.0);
        assertSame(original, parser.getDefaultNamespace());

        VectorTerm defaultResult = (VectorTerm) parser.parse("v + 1", null);
        assertEquals(2.0, defaultResult.getComponents().get(0).evalD(null), 0.0);
        assertEquals(3.0, defaultResult.getComponents().get(1).evalD(null), 0.0);

        assertThrows(ParseException.class, () -> parser.parse("[1, 2] + [3]", temporary));
        assertSame(original, parser.getDefaultNamespace());
        assertEquals(3.0, parser.parse("var(\"temporary_var\", 3)", temporary).evalD(null), 0.0);
        assertNull(temporary.resolveSymbol("temporary_var"));
    }

    @Test
    @STTM("SNAP-4335")
    public void explicitNamespaceCanResolveANameAsScalarInsteadOfVector() throws ParseException {
        DefaultNamespace original = new DefaultNamespace();
        original.registerSymbol(SymbolFactory.createConstant("B1", 1.0));
        original.registerSymbol(new VectorNodeSymbol("v", new String[]{"B1"}));
        DefaultNamespace temporary = new DefaultNamespace();
        temporary.registerSymbol(SymbolFactory.createConstant("v", 10.0));
        ParserImpl parser = new ParserImpl(original);

        Term scalar = parser.parse("v + 1", temporary);
        assertFalse(scalar.isV());
        assertEquals(11.0, scalar.evalD(null), 0.0);
        assertTrue(parser.parse("v + 1").isV());
        assertSame(original, parser.getDefaultNamespace());
    }

    @Test
    @STTM("SNAP-4335")
    public void handlesEscapedBandNamesAndFunctionSymbolNameCollisions() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(SymbolFactory.createConstant("blue,[one]", 1.0));
        namespace.registerSymbol(SymbolFactory.createConstant("blue, two", 2.0));
        namespace.registerSymbol(new VectorNodeSymbol("avg", new String[]{"'blue,[one]'", "'blue, two'"}));

        VectorTerm vector = (VectorTerm) new ParserImpl(namespace).parse("avg(['blue,[one]', 'blue, two'], 10) + avg");

        assertEquals(6.5, vector.getComponents().get(0).evalD(null), 0.0);
        assertEquals(8.0, vector.getComponents().get(1).evalD(null), 0.0);
        assertThrows(ParseException.class, () -> new ParserImpl(namespace).parse("[avg, 1]"));
    }

    @Test
    @STTM("SNAP-4335")
    public void reportsTheFailingScalarComponentAndRejectsMismatchedVectors() {
        ParseException error = assertThrows(ParseException.class, () -> new ParserImpl().parse("[1, missing] + 1"));

        assertTrue(error.getMessage().contains("component 2"));
        assertThrows(ParseException.class, () -> new ParserImpl().parse("avg([1, 2], [3])"));
    }

    @Test
    @STTM("SNAP-4335")
    public void scalarFunctionNamesAndNanAreNotResolvedAsSymbols() throws ParseException {
        DefaultNamespace delegate = new DefaultNamespace();
        Namespace namespace = mock(Namespace.class);
        when(namespace.resolveFunction(anyString(), any(Term[].class))).thenAnswer(call -> delegate.resolveFunction(call.getArgument(0), call.getArgument(1)));

        assertEquals(2.0, new ParserImpl(namespace).parse("sqrt(4)").evalD(null), 0.0);
        assertTrue(Double.isNaN(new ParserImpl(namespace).parse("NaN").evalD(null)));

        VectorTerm vector = (VectorTerm) new ParserImpl(namespace).parse("sqrt([4, 9])");
        assertEquals(3.0, vector.getComponents().get(1).evalD(null), 0.0);
        verify(namespace, never()).resolveSymbol(anyString());
    }
}
