/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.esa.snap.dem.dataio;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.junit.Test;

import static org.junit.Assert.*;

/**

 */
public class TestDescriptorLoadedAsService {

    @Test
    @STTM("SNAP-4411")
    public void testAllDescriptorsAreLoaded() {
        checkDescriptorIsLoaded("ACE30");
        checkDescriptorIsLoaded("ACE2_5Min");
        checkDescriptorIsLoaded("CDEM");
        checkDescriptorIsLoaded("SRTM 3Sec");
        checkDescriptorIsLoaded("SRTM 1Sec Grid");
        checkDescriptorIsLoaded("SRTM 1Sec HGT");
        checkDescriptorIsLoaded("ASTER 1sec GDEM");
        checkDescriptorIsLoaded("Copernicus 90m Global DEM");
        checkDescriptorIsLoaded("Copernicus 30m Global DEM");
    }

    private static void checkDescriptorIsLoaded(String name) {
        final ElevationModelRegistry registry = ElevationModelRegistry.getInstance();
        final ElevationModelDescriptor descriptor = registry.getDescriptor(name);
        assertNotNull(descriptor);
    }

}
