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

public class AESBEOS2025CropModelDescriptor extends AAFCCropModelDescriptor {

    public static final String NAME = "AAFC Canada 2025 Crop";

    public AESBEOS2025CropModelDescriptor() {
        super(2025,
                "ab_v1", "bc_v1", "mb_v1", "nb_v1", "nl_v1", "ns_v1",
                "on_v1", "pe_v1", "qc_v1", "sk_v1", "yt_v1");
    }
}
