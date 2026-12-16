package org.esa.snap.core.jexp.impl;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.dataop.barithm.VectorNodeSymbol;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.VectorSymbol;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class VectorSymbolResolverTest {


    @Test
    @STTM("SNAP-4335")
    public void resolvesScalarSymbolsInOrderIncludingEscapedAndRepeatedNames() throws ParseException {
        NamespaceImpl namespace = new NamespaceImpl();
        Symbol first = SymbolFactory.createConstant("B1", 1.5);
        Symbol second = SymbolFactory.createConstant("blue band", 2);
        Symbol third = SymbolFactory.createConstant("band's flag", true);

        namespace.registerSymbol(first);
        namespace.registerSymbol(second);
        namespace.registerSymbol(third);
        VectorSymbol vector = vector("B1", "'blue band'", "'band''s flag'", "B1");

        Term[] components = VectorSymbolResolver.resolve(vector, namespace);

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
    public void resolvesSameNameAgainstEachProvidedNamespace() throws ParseException {
        NamespaceImpl first = new NamespaceImpl();
        NamespaceImpl second = new NamespaceImpl();
        Symbol firstSymbol = SymbolFactory.createConstant("B1", 1);
        Symbol secondSymbol = SymbolFactory.createConstant("B1", 2);
        first.registerSymbol(firstSymbol);
        second.registerSymbol(secondSymbol);
        VectorSymbol vector = vector("B1");

        assertSame(firstSymbol, ((Term.Ref) VectorSymbolResolver.resolve(vector, first)[0]).getSymbol());
        assertSame(secondSymbol, ((Term.Ref) VectorSymbolResolver.resolve(vector, second)[0]).getSymbol());
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsNullOrEmptyComponentLists() {
        VectorSymbol vector = mock(VectorSymbol.class);
        NamespaceImpl namespace = new NamespaceImpl();
        when(vector.getComponentNames()).thenReturn(null, Collections.emptyList());

        for (int i = 0; i < 2; i++) {
            ParseException error = assertThrows(ParseException.class, () -> VectorSymbolResolver.resolve(vector, namespace));
            assertEquals("A vector must contain at least one component", error.getMessage());
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsNullComponentNames() {
        VectorSymbol vector = mock(VectorSymbol.class);
        when(vector.getComponentNames()).thenReturn(Arrays.asList("B1", null));
        NamespaceImpl namespace = new NamespaceImpl();
        namespace.registerSymbol(SymbolFactory.createConstant("B1", 1));

        ParseException error = assertThrows(ParseException.class, () -> VectorSymbolResolver.resolve(vector, namespace));
        assertEquals("A vector component must name a scalar symbol", error.getMessage());
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsComponentsThatAreNotSingleSymbolNames() {
        NamespaceImpl namespace = new NamespaceImpl();

        for (String invalid : new String[]{"", " ", "123", "true", "[B1]", "B1 + B2", "B1 B2", "'B1' 'B2'"}) {
            VectorSymbol vector = mock(VectorSymbol.class);
            when(vector.getComponentNames()).thenReturn(List.of(invalid));

            ParseException error = assertThrows(invalid, ParseException.class, () -> VectorSymbolResolver.resolve(vector, namespace));
            assertEquals("Invalid vector component reference '" + invalid + "'", error.getMessage());
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsMissingAndVectorValuedSymbols() {
        NamespaceImpl namespace = new NamespaceImpl();
        namespace.registerSymbol(new VectorNodeSymbol("nested", new String[]{"B1"}));
        Symbol otherVector = mock(Symbol.class);
        when(otherVector.getName()).thenReturn("otherVector");
        when(otherVector.getRetType()).thenReturn(Term.TYPE_V);
        namespace.registerSymbol(otherVector);

        for (String invalid : new String[]{"missing", "nested", "otherVector"}) {
            ParseException error = assertThrows(invalid, ParseException.class, () -> VectorSymbolResolver.resolve(vector(invalid), namespace));
            assertEquals("Undefined or vector-valued component '" + invalid + "'", error.getMessage());
        }
    }

    private static VectorSymbol vector(String... names) {
        return new VectorNodeSymbol("vector", names);
    }
}
