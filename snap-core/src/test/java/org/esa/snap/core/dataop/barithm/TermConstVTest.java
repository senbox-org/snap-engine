package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.esa.snap.core.jexp.Term.TYPE_S;
import static org.esa.snap.core.jexp.Term.TYPE_V;
import static org.junit.Assert.*;
import static org.junit.Assert.fail;

public class TermConstVTest {

    @Test
    public void testConstructionAndGetter() {
        final String[] values = {"bibi", "tina", "amadeus", "sabrina"};
        Term.ConstV constV = new Term.ConstV(values);

        assertEquals("bibi,tina,amadeus,sabrina", constV.toString());
        assertEquals(TYPE_V, constV.getRetType());
        assertArrayEquals(values, constV.getValues());
        assertArrayEquals(values, constV.evalV(null));
    }

    @Test
    public void testInvalidConversions() {
        Term.ConstV constV = new Term.ConstV(new String[] {"aha", "yoho"});

        try {
            constV.evalB(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }

        try {
            constV.evalI(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }

        try {
            constV.evalD(null);
            fail("EvalException expected");
        } catch (EvalException expected) {
        }
    }
}
