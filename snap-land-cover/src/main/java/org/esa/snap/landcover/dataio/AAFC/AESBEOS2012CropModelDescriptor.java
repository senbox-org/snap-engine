/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package org.esa.snap.landcover.dataio.AAFC;

/**
 * The 2012 inventory as AAFC now publishes it: one archive per province, version 4.
 * It replaces the UTM zone files (versions 2 and 3), of which zone 19 was never published.
 * There is no 2012 inventory of Newfoundland and Labrador.
 */
public class AESBEOS2012CropModelDescriptor extends AAFCCropModelDescriptor {

    public static final String NAME = "AAFC Canada 2012 Crop";

    public AESBEOS2012CropModelDescriptor() {
        super(2012,
                "ab_v4", "bc_v4", "mb_v4", "nb_v4", "ns_v4",
                "on_v4", "pe_v4", "qc_v4", "sk_v4");
    }
}
