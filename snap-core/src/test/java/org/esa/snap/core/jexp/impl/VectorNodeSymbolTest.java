package org.esa.snap.core.jexp.impl;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.VectorSymbol;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class VectorNodeSymbolTest {


    @Test
    @STTM("SNAP-4335")
    public void testConstruction() {
        final VectorNodeSymbol vectorNodeSymbol = new VectorNodeSymbol("grete", new String[]{"baum", "strauch", "gebüsch", "zeugs"});

        assertEquals("grete", vectorNodeSymbol.getName());
        assertEquals(Term.TYPE_V, vectorNodeSymbol.getRetType());
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorSymbolsCannotBeEvaluatedAsScalars() {
        VectorNodeSymbol vector = new VectorNodeSymbol("v", new String[]{"1"});

        assertFalse(vector.isConst());
        assertThrows(EvalException.class, () -> vector.evalB(null));
        assertThrows(EvalException.class, () -> vector.evalI(null));
        assertThrows(EvalException.class, () -> vector.evalD(null));
        assertThrows(EvalException.class, () -> vector.evalS(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsAComponentMadeBlankAfterConstruction() {
        String[] components = {"1"};
        VectorNodeSymbol vector = new VectorNodeSymbol("v", components);
        components[0] = " ";

        EvalException error = assertThrows(EvalException.class, () -> vector.evalV((VectorEvalEnv) NamespaceImpl::new));
        assertTrue(error.getCause() instanceof ParseException);
    }

    @Test
    @STTM("SNAP-4335")
    public void resolvesScalarSymbolsInOrderIncludingEscapedAndRepeatedNames() {
        NamespaceImpl namespace = new NamespaceImpl();
        Symbol first = SymbolFactory.createConstant("B1", 1.5);
        Symbol second = SymbolFactory.createConstant("blue band", 2);
        Symbol third = SymbolFactory.createConstant("band's flag", true);
        namespace.registerSymbol(first);
        namespace.registerSymbol(second);
        namespace.registerSymbol(third);

        VectorNodeSymbol vector = new VectorNodeSymbol("v", new String[]{"B1", "'blue band'", "'band''s flag'", "B1"});
        Term[] components = vector.evalV((VectorEvalEnv) () -> namespace);

        assertEquals(4, components.length);
        assertSame(first, ((Term.Ref) components[0]).getSymbol());
        assertSame(second, ((Term.Ref) components[1]).getSymbol());
        assertSame(third, ((Term.Ref) components[2]).getSymbol());
        assertSame(first, ((Term.Ref) components[3]).getSymbol());
        assertEquals(1.5, components[0].evalD(null), 0.0);
        assertEquals(2, components[1].evalI(null));
        assertTrue(components[2].evalB(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void resolvesSameNameAgainstEachProvidedNamespace() {
        NamespaceImpl first = new NamespaceImpl();
        NamespaceImpl second = new NamespaceImpl();
        Symbol firstSymbol = SymbolFactory.createConstant("B1", 1);
        Symbol secondSymbol = SymbolFactory.createConstant("B1", 2);
        first.registerSymbol(firstSymbol);
        second.registerSymbol(secondSymbol);
        VectorNodeSymbol vector = new VectorNodeSymbol("v", new String[]{"B1"});

        assertSame(firstSymbol, ((Term.Ref) vector.evalV((VectorEvalEnv) () -> first)[0]).getSymbol());
        assertSame(secondSymbol, ((Term.Ref) vector.evalV((VectorEvalEnv) () -> second)[0]).getSymbol());
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsInvalidComponentsFromOtherVectorSymbols() throws ParseException {
        NamespaceImpl namespace = new NamespaceImpl();
        VectorSymbol vector = mock(VectorSymbol.class);
        when(vector.getName()).thenReturn("v");
        namespace.registerSymbol(vector);
        when(vector.resolveComponentExpressions(namespace)).thenReturn(null, Collections.emptyList(), Arrays.asList("B1", null), List.of(" "));

        ParserImpl parser = new ParserImpl(namespace);
        for (int i = 0; i < 4; i++) {
            assertThrows(ParseException.class, () -> parser.parse("v"));
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void parserRejectsNestedVectorTermsAndAssignmentsFromOtherVectorSymbols() throws ParseException {
        NamespaceImpl namespace = new NamespaceImpl();
        Symbol otherVector = mock(Symbol.class);
        when(otherVector.getName()).thenReturn("otherVector");
        when(otherVector.getRetType()).thenReturn(Term.TYPE_V);

        namespace.registerSymbol(otherVector);
        VectorSymbol vector = mock(VectorSymbol.class);
        when(vector.getName()).thenReturn("v");
        when(vector.resolveComponentExpressions(namespace)).thenReturn(List.of("otherVector + 1"), List.of("var(\"x\", 1) = 2"));
        namespace.registerSymbol(vector);

        ParserImpl parser = new ParserImpl(namespace, false);
        assertThrows(ParseException.class, () -> parser.parse("v"));
        assertThrows(ParseException.class, () -> parser.parse("v"));
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsInvalidScalarAndVectorValuedComponents() {
        NamespaceImpl namespace = new NamespaceImpl();
        namespace.registerSymbol(SymbolFactory.createConstant("B1", 1));
        namespace.registerSymbol(SymbolFactory.createConstant("B2", 2));
        namespace.registerSymbol(new VectorNodeSymbol("nested", new String[]{"B1"}));
        Symbol otherVector = mock(Symbol.class);
        when(otherVector.getName()).thenReturn("otherVector");
        when(otherVector.getRetType()).thenReturn(Term.TYPE_V);
        namespace.registerSymbol(otherVector);

        for (String invalid : new String[]{"[B1]", "B1 +", "B1 B2", "'B1' 'B2'", "missing", "nested", "nested + 1", "otherVector", "otherVector + 1", "var(\"x\", 1) = 2"}) {
            VectorNodeSymbol vector = new VectorNodeSymbol("v", new String[]{invalid});
            assertThrows(invalid, EvalException.class, () -> vector.evalV((VectorEvalEnv) () -> namespace));
        }
    }
}
