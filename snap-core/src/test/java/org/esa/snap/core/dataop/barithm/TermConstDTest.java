package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.esa.snap.core.jexp.Term.TYPE_B;
import static org.esa.snap.core.jexp.Term.TYPE_D;
import static org.junit.Assert.*;

public class TermConstDTest {

    @Test
    @STTM("SNAP-4335")
    public void testConstructionAndGetter() {
        Term.ConstD constD = new Term.ConstD(107.442);

        assertEquals("107.442", constD.toString());
        assertEquals(107.442, constD.getValue(), 1e-8);
        assertEquals(TYPE_D, constD.getRetType());

        assertTrue(constD.evalB(null));
        assertEquals(107, constD.evalI(null));
        assertEquals(107.442, constD.evalD(null), 1e-8);
        assertEquals("107.442", constD.evalS(null));
        assertThrows(EvalException.class, () -> constD.evalV(null));
    }

    @SuppressWarnings("DataFlowIssue")
    @Test
    @STTM("SNAP-4335")
    public void testLookup() {
        Term.ConstD lookup = Term.ConstD.lookup(Double.NaN);
        assertEquals("NaN", lookup.toString());

        lookup = Term.ConstD.lookup(0.0);
        assertEquals("0.0", lookup.toString());

        lookup = Term.ConstD.lookup(0.5);
        assertEquals("0.5", lookup.toString());

        lookup = Term.ConstD.lookup(1.0);
        assertEquals("1.0", lookup.toString());

        lookup = Term.ConstD.lookup(2.0);
        assertEquals("2.0", lookup.toString());

        lookup = Term.ConstD.lookup(Math.PI);
        assertEquals("3.141592653589793", lookup.toString());

        lookup = Term.ConstD.lookup(Math.E);
        assertEquals("2.718281828459045", lookup.toString());

        assertNull(Term.ConstD.lookup(12.14));
    }
}
