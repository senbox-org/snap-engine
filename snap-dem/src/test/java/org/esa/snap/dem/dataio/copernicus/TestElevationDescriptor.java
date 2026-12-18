package org.esa.snap.dem.dataio.copernicus;

import org.esa.snap.dem.dataio.copernicus.copernicus30m.Copernicus30mElevationModelDescriptor;
import org.esa.snap.dem.dataio.copernicus.copernicus90m.Copernicus90mElevationModelDescriptor;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;


public class TestElevationDescriptor {

    @Test
    public void testCreateCopernicus90mDescriptors() {

        Copernicus90mElevationModelDescriptor descriptor = new Copernicus90mElevationModelDescriptor();

        assertEquals("Copernicus 90m Global DEM", descriptor.getName());
        assertEquals(0.0f, descriptor.getNoDataValue(), 0.0f);
        assertEquals(360 * 1200, descriptor.getRasterWidth());
        assertEquals(180 * 1200, descriptor.getRasterHeight());
        assertEquals(1, descriptor.getTileWidthInDegrees());
        assertEquals(1200, descriptor.getTileWidth());
        assertEquals(360, descriptor.getNumXTiles());
        assertEquals(180, descriptor.getNumYTiles());
        assertTrue(descriptor.canBeDownloaded());
    }

    @Test
    public void testCreateCopernicus30mDescriptors() {

        Copernicus30mElevationModelDescriptor descriptor = new Copernicus30mElevationModelDescriptor();

        assertEquals("Copernicus 30m Global DEM", descriptor.getName());
        assertEquals(0.0f, descriptor.getNoDataValue(), 0.0f);
        assertEquals(360 * 3600, descriptor.getRasterWidth());
        assertEquals(180 * 3600, descriptor.getRasterHeight());
        assertEquals(1, descriptor.getTileWidthInDegrees());
        assertEquals(3600, descriptor.getTileWidth());
        assertEquals(360, descriptor.getNumXTiles());
        assertEquals(180, descriptor.getNumYTiles());
        assertTrue(descriptor.canBeDownloaded());
    }
}
