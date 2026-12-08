package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.esa.snap.core.jexp.Term.TYPE_I;
import static org.esa.snap.core.jexp.Term.TYPE_S;
import static org.junit.Assert.*;

public class TermConstSTest {

    @Test
    public void testConstructionAndGetter() {
        Term.ConstS constS = new Term.ConstS("henna");

        assertEquals("\"henna\"", constS.toString());
        assertEquals("henna", constS.getValue());
        assertEquals(TYPE_S, constS.getRetType());

        assertEquals("henna", constS.evalS(null));
        assertArrayEquals(new String[]{"henna"}, constS.evalV(null));
    }

    @Test
    public void testInvalidConversions() {
        Term.ConstS constS = new Term.ConstS("henna");

        try {
            constS.evalB(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }

        try {
            constS.evalI(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }

        try {
            constS.evalD(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }
    }
}
