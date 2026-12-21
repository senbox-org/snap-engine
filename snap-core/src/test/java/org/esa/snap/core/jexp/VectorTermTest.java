package org.esa.snap.core.jexp;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.Term.VectorTerm;

import org.esa.snap.core.jexp.impl.TermDecompiler;
import org.esa.snap.core.jexp.impl.TermDerivator;
import org.esa.snap.core.jexp.impl.TermSimplifier;
import org.esa.snap.core.jexp.impl.SymbolFactory;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class VectorTermTest {


    @Test
    @STTM("SNAP-4335")
    public void vectorReferenceDelegatesEvaluationToItsSymbol() {
        Symbol symbol = mock(Symbol.class);
        EvalEnv env = mock(EvalEnv.class);
        Term[] components = {new Term.ConstI(7)};
        when(symbol.getRetType()).thenReturn(Term.TYPE_V);
        when(symbol.evalV(env)).thenReturn(components);

        Term reference = new Term.Ref(symbol);
        assertTrue(reference.isV());
        assertSame(components, reference.evalV(env));
        verify(symbol).evalV(env);
    }

    @Test
    @STTM("SNAP-4335")
    public void keepsVectorComponentsConnectedToTheInputArray() {
        Term first = new Term.ConstI(1);
        Term second = new Term.ConstD(2.0);
        Term[] input = {first, second};
        VectorTerm vector = new VectorTerm(input);
        input[0] = second;

        assertTrue(vector.isV());
        assertEquals(2, vector.getComponents().size());
        assertSame(second, vector.getComponents().get(0));
        Term term = vector;
        assertSame(input, term.evalV(null));

        vector.getComponents().set(0, first);
        assertSame(first, input[0]);
        term.evalV(null)[1] = first;
        assertSame(first, vector.getComponents().get(1));
        assertThrows(UnsupportedOperationException.class, () -> vector.getComponents().add(second));

        Term[] children = vector.getChildren();
        children[0] = second;
        assertSame(first, vector.getComponents().get(0));
        assertTrue(new VectorTerm(first).isV());
        assertFalse(first.isV());
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsInvalidComponentsAndScalarEvaluation() {
        assertThrows(IllegalArgumentException.class, () -> new VectorTerm());
        assertThrows(NullPointerException.class, () -> new VectorTerm((Term[]) null));
        assertThrows(NullPointerException.class, () -> new VectorTerm((Term) null));

        VectorTerm vector = new VectorTerm(new Term.ConstI(1));
        assertThrows(IllegalArgumentException.class, () -> new VectorTerm(vector));
        assertThrows(EvalException.class, () -> vector.evalB(null));
        assertThrows(EvalException.class, () -> vector.evalI(null));
        assertThrows(EvalException.class, () -> vector.evalD(null));
        assertThrows(EvalException.class, () -> new Term.ConstI(1).evalV(null));
        assertEquals(1, vector.getComponents().get(0).evalI(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void isConstantOnlyWhenItsComponentsAreConstant() {
        Term constant = new Term.ConstI(1);
        Term variable = new Term.Ref(new SymbolFactory.VariableD("x", 2.0));

        assertTrue(new VectorTerm(constant).isConst());
        assertFalse(new VectorTerm(constant, variable).isConst());
    }

    @Test
    @STTM("SNAP-4335")
    public void vectorTextAndComparisonRespectComponentOrder() {
        VectorTerm first = new VectorTerm(new Term.ConstI(1), new Term.ConstI(2));
        VectorTerm same = new VectorTerm(new Term.ConstI(1), new Term.ConstI(2));
        VectorTerm reversed = new VectorTerm(new Term.ConstI(2), new Term.ConstI(1));

        assertEquals("[1, 2]", first.toString());
        assertEquals(0, first.compare(same));
        assertTrue(first.compare(reversed) < 0);
        assertTrue(reversed.compare(first) > 0);
    }

    @Test
    @STTM("SNAP-4335")
    public void existingTermVisitorsCanRemainSourceCompatible() throws NoSuchMethodException {
        assertTrue(TermVisitor.class.getMethod("visit", VectorTerm.class).isDefault());
    }

    @Test
    @STTM("SNAP-4335")
    public void visitorsHandleEachComponent() {
        VectorTerm vector = new VectorTerm(new Term.Add(new Term.ConstI(1), new Term.ConstI(2)), new Term.ConstD(4));
        assertEquals("[1 + 2, 4.0]", new TermDecompiler().decompile(vector));

        VectorTerm transformed = (VectorTerm) new AbstractTermTransformer() {}.apply(vector);
        assertEquals(3, transformed.getComponents().get(0).evalI(null));

        VectorTerm simplified = (VectorTerm) new TermSimplifier().apply(vector);
        assertEquals(3, simplified.getComponents().get(0).evalI(null));

        VectorTerm derivative = (VectorTerm) new TermDerivator(null).apply(vector);
        assertEquals(0.0, derivative.getComponents().get(0).evalD(null), 0.0);
        assertEquals(0.0, derivative.getComponents().get(1).evalD(null), 0.0);
        assertEquals(3, vector.getComponents().get(0).evalI(null));
        assertEquals(4.0, vector.getComponents().get(1).evalD(null), 0.0);
    }
}
