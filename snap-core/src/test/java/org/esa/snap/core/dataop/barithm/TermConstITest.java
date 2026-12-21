package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.esa.snap.core.jexp.Term.TYPE_I;
import static org.junit.Assert.*;

public class TermConstITest {

    @Test
    @STTM("SNAP-4335")
    public void testConstructionAndGetter() {
        Term.ConstI constI = new Term.ConstI(-19);

        assertEquals("-19", constI.toString());
        assertEquals(-19, constI.getValue());
        assertEquals(TYPE_I, constI.getRetType());

        assertTrue(constI.evalB(null));
        assertEquals(-19, constI.evalI(null));
        assertEquals(-19.0, constI.evalD(null), 1e-8);
        assertEquals("-19", constI.evalS(null));
        assertThrows(EvalException.class, () -> constI.evalV(null));
    }

    @SuppressWarnings("DataFlowIssue")
    @Test
    @STTM("SNAP-4335")
    public void testLookup() {
        Term.ConstI lookup = Term.ConstI.lookup(0);
        assertEquals("0", lookup.toString());

        lookup = Term.ConstI.lookup(1);
        assertEquals("1", lookup.toString());

        lookup = Term.ConstI.lookup(2);
        assertEquals("2", lookup.toString());

        assertNull(Term.ConstI.lookup(11));
    }
}
