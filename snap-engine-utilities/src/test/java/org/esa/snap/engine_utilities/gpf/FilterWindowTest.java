package org.esa.snap.engine_utilities.gpf;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.awt.Rectangle;

import static org.junit.Assert.*;

public class FilterWindowTest {

    @Test
    public void testSourceRectangleIsClampedNotDropped() {
        final FilterWindow window = new FilterWindow(FilterWindow.SIZE_11x11); // half = 5
        // penultimate tile of a 1027 px wide image with 512 px tiles: only 3 columns exist to its right
        final Rectangle r = window.getSourceTileRectangle(512, 0, 512, 512, 1027, 1027);
        assertEquals(507, r.x);
        assertEquals(1027, r.x + r.width);          // was 1024: the 3 existing columns were left out
        assertEquals(0, r.y);
        assertEquals(517, r.y + r.height);

        // interior tile: full margin
        assertEquals(new Rectangle(95, 95, 20, 20), window.getSourceTileRectangle(100, 100, 10, 10, 1000, 1000));
        // tile at the top-left corner close to the edge (x0 < half)
        assertEquals(new Rectangle(0, 0, 18, 18), window.getSourceTileRectangle(3, 3, 10, 10, 1000, 1000));
        // whole image
        assertEquals(new Rectangle(0, 0, 50, 40), window.getSourceTileRectangle(0, 0, 50, 40, 50, 40));
    }

    @Test
    public void testParseWindowSize() {
        assertEquals(3, FilterWindow.parseWindowSize(FilterWindow.SIZE_3x3));
        assertEquals(21, FilterWindow.parseWindowSize(FilterWindow.SIZE_21x21));
        assertEquals(19, FilterWindow.parseWindowSize("19x19"));
        for (String bad : new String[]{null, "", "4x4", "3x5", "abc", "0x0"}) {
            try {
                FilterWindow.parseWindowSize(bad);
                fail("must reject " + bad);
            } catch (IllegalArgumentException expected) {
                // ok (used to return 0, a 0x0 window)
            }
        }
    }

    @Test
    public void testUnitTypes() {
        assertEquals(Unit.UnitType.ABS_PHASE, Unit.getUnitType(Unit.ABS_PHASE));   // was PHASE
        assertEquals(Unit.UnitType.PHASE, Unit.getUnitType(Unit.PHASE));
        assertEquals(Unit.UnitType.CENTIMETERS, Unit.getUnitType(Unit.CENTIMETERS)); // was METERS
        assertEquals(Unit.UnitType.METERS, Unit.getUnitType(Unit.METERS));
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType(Unit.MICROMETERS));  // was METERS
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType("millimeters"));
        assertEquals(Unit.UnitType.NANOSECONDS, Unit.getUnitType(Unit.NANOSECONDS));
        assertEquals(Unit.UnitType.NANOSECONDS, Unit.getUnitType("nanoseconds"));  // was UNKNOWN
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType("dimensionless"));   // was NANOSECONDS
        assertEquals(Unit.UnitType.INTENSITY_DB, Unit.getUnitType(Unit.INTENSITY_DB));
        assertEquals(Unit.UnitType.AMPLITUDE_DB, Unit.getUnitType("Amplitude_dB"));
        assertEquals(Unit.UnitType.INTENSITY, Unit.getUnitType("INTENSITY"));
        assertEquals(Unit.UnitType.REAL, Unit.getUnitType(Unit.REAL));
        assertEquals(Unit.UnitType.IMAGINARY, Unit.getUnitType(Unit.IMAGINARY));
        assertEquals(Unit.UnitType.COHERENCE, Unit.getUnitType(Unit.COHERENCE));
        assertEquals(Unit.UnitType.METERS_PER_DAY, Unit.getUnitType(Unit.METERS_PER_DAY));
        assertEquals(Unit.UnitType.DEGREES, Unit.getUnitType(Unit.DEGREES));
        assertEquals(Unit.UnitType.RADIANS, Unit.getUnitType(Unit.RADIANS));
        assertEquals(Unit.UnitType.BIT, Unit.getUnitType(Unit.BIT));
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType("orbit"));           // contains "bit"
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType((String) null));

        final Band band = new Band("b", ProductData.TYPE_FLOAT32, 1, 1);
        assertEquals(Unit.UnitType.UNKNOWN, Unit.getUnitType(band));
        band.setUnit(Unit.ABS_PHASE);
        assertEquals(Unit.UnitType.ABS_PHASE, Unit.getUnitType(band));
    }
}
