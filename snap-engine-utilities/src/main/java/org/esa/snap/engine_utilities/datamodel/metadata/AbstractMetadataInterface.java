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
package org.esa.snap.engine_utilities.datamodel.metadata;

/**
 * @deprecated not used outside this module and parallel to
 * {@link org.esa.snap.engine_utilities.datamodel.AbstractMetadata}, which every reader and operator uses; it will
 * be removed. (Its metadata version and layout differ from that class: SAR attributes live in a SAR_Metadata
 * sub-element here, flat at the root there.)
 * <p>
 * Interface into AbstractedMetadata
 */
@Deprecated(forRemoval = true)
public interface AbstractMetadataInterface {
}
