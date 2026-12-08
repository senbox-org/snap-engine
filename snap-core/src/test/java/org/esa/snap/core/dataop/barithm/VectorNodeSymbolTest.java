package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class VectorNodeSymbolTest {

    @Test
    @STTM("SNAP-4335")
    public void testConstruction() {
        final VectorNodeSymbol vectorNodeSymbol = new VectorNodeSymbol("grete", new String[]{"baum", "strauch", "gebüsch", "zeugs"});

        assertEquals("grete", vectorNodeSymbol.getName());
        assertEquals(Term.TYPE_V, vectorNodeSymbol.getRetType());
    }
}
