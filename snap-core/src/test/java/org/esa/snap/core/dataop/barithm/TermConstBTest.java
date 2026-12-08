package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.esa.snap.core.jexp.Term.TYPE_B;
import static org.junit.Assert.*;

public class TermConstBTest {

    @Test
    public void testConstructionAndGetter() {
        Term.ConstB constB = new Term.ConstB(false);

        assertEquals("false", constB.toString());
        assertFalse(constB.getValue());
        assertEquals(TYPE_B, constB.getRetType());

        assertFalse(constB.evalB(null));
        assertEquals(0, constB.evalI(null));
        assertEquals(0.0, constB.evalD(null), 1e-8);
        assertEquals("false", constB.evalS(null));
        assertArrayEquals(new String[]{"false"}, constB.evalV(null));
    }
}
