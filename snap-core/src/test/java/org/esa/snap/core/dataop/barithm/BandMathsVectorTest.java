package org.esa.snap.core.dataop.barithm;

import com.bc.ceres.annotation.STTM;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;


public class BandMathsVectorTest {


    @Test
    @STTM("SNAP-4335")
    public void preservesOrderedBandFunctionConstantAndExpressionComponents() {
        List<String> components = new ArrayList<>(List.of("B1", "sqrt(B2)", "42.0", "avg(B3, B4) + 1"));
        BandMathsVector vector = new BandMathsVector("blue_bands", components);

        assertEquals("blue_bands", vector.getName());
        assertEquals(List.of("B1", "sqrt(B2)", "42.0", "avg(B3, B4) + 1"), vector.getComponents());

        components.set(0, "changed");
        assertEquals("B1", vector.getComponents().get(0));
        assertThrows(UnsupportedOperationException.class, () -> vector.getComponents().set(0, "changed"));
    }

    @Test
    @STTM("SNAP-4335")
    public void allowsSingleComponentAndNamesRequiringEscaping() {
        BandMathsVector vector = new BandMathsVector("blue bands", List.of("'blue band'"));

        assertEquals("blue bands", vector.getName());
        assertEquals(List.of("'blue band'"), vector.getComponents());
        assertEquals(List.of("B1", "B1"), new BandMathsVector("repeated", List.of("B1", "B1")).getComponents());
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsInvalidNamesAndComponents() {
        for (String name : Arrays.asList(null, "", "  ", "NaN")) {
            assertThrows(IllegalArgumentException.class, () -> new BandMathsVector(name, List.of("B1")));
        }

        assertThrows(IllegalArgumentException.class, () -> new BandMathsVector("v", null));
        assertThrows(IllegalArgumentException.class, () -> new BandMathsVector("v", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BandMathsVector("v", Arrays.asList("B1", null)));
        assertThrows(IllegalArgumentException.class, () -> new BandMathsVector("v", List.of("  ")));
    }
}
