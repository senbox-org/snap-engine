/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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

public class AESBEOS2023CropModelDescriptor extends AAFCCropModelDescriptor {

    public static final String NAME = "AAFC Canada 2023 Crop";

    public AESBEOS2023CropModelDescriptor() {
        super(2023,
                "ab_v4", "bc_v4", "mb_v5", "nb_v4", "nl_v4", "ns_v4",
                "on_v4", "pe_v4", "qc_v4", "sk_v4", "yt_v4");
    }
}
