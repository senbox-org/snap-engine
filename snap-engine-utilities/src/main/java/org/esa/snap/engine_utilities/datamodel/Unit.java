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
package org.esa.snap.engine_utilities.datamodel;

import org.esa.snap.core.datamodel.Band;

/**
 * Valid unit values
 */
public final class Unit {

    public static final String AMPLITUDE = "amplitude";
    public static final String INTENSITY = "intensity";
    public static final String PHASE = "phase";
    public static final String ABS_PHASE = "abs_phase";
    public static final String COHERENCE = "coherence";

    public static final String REAL = "real";
    public static final String IMAGINARY = "imaginary";

    public static final String DB = "db";

    public static final String AMPLITUDE_DB = AMPLITUDE + '_' + DB;
    public static final String INTENSITY_DB = INTENSITY + '_' + DB;

    public static final String METERS = "meters";
    public static final String CENTIMETERS = "centimeters";
    public static final String MICROMETERS = "micrometers";
    public static final String NANOMETERS = "nanometers";
    public static final String METERS_PER_DAY = "m/day";

    public static final String CLASS = "class";
    public static final String INDEX = "index";
    public static final String SOIL_MOISTURE = "m^3water/m^3soil";

    // tiepoint grid units

    public static final String DEGREES = "deg";
    public static final String RADIANS = "radians";
    public static final String NANOSECONDS = "ns";

    // temporary unit, should be removed later and use bit mask
    public static final String BIT = "bit";

    public enum UnitType {
        AMPLITUDE, INTENSITY, REAL, IMAGINARY, PHASE, ABS_PHASE, COHERENCE,
        AMPLITUDE_DB, INTENSITY_DB,
        METERS, CENTIMETERS, METERS_PER_DAY,
        CLASS, INDEX, SOIL_MOISTURE,
        DEGREES, RADIANS, NANOSECONDS, BIT, UNKNOWN
    }

    public static UnitType getUnitType(final Band sourceBand) {

        if (sourceBand.getUnit() == null) {
            return UnitType.UNKNOWN;
        }
        return getUnitType(sourceBand.getUnit());
    }

    /**
     * Classifies a unit string. Specific names are checked before the names they contain (abs_phase before phase,
     * centimeters before meters); short units ("ns", "bit") must match exactly.
     */
    public static UnitType getUnitType(final String unitString) {
        if (unitString == null) {
            return UnitType.UNKNOWN;
        }
        final String unit = unitString.trim().toLowerCase(java.util.Locale.ROOT);
        if (unit.contains(AMPLITUDE)) {
            if (unit.contains(DB)) {
                return UnitType.AMPLITUDE_DB;
            } else {
                return UnitType.AMPLITUDE;
            }
        } else if (unit.contains(INTENSITY)) {
            if (unit.contains(DB)) {
                return UnitType.INTENSITY_DB;
            } else {
                return UnitType.INTENSITY;
            }
        } else if (unit.contains(ABS_PHASE)) {
            return UnitType.ABS_PHASE;
        } else if (unit.contains(PHASE)) {
            return UnitType.PHASE;
        } else if (unit.contains(REAL)) {
            return UnitType.REAL;
        } else if (unit.contains(IMAGINARY)) {
            return UnitType.IMAGINARY;
        } else if (unit.contains(CENTIMETERS)) {
            return UnitType.CENTIMETERS;
        } else if (unit.contains(MICROMETERS) || unit.contains(NANOMETERS) || unit.contains("millimeters")
                || unit.contains("kilometers")) {
            return UnitType.UNKNOWN; // no unit type for these; they are not meters
        } else if (unit.contains(METERS)) {
            return UnitType.METERS;
        } else if (unit.contains(METERS_PER_DAY)) {
            return UnitType.METERS_PER_DAY;
        } else if (unit.contains(COHERENCE)) {
            return UnitType.COHERENCE;
        } else if (unit.contains(CLASS)) {
            return UnitType.CLASS;
        } else if (unit.contains(INDEX)) {
            return UnitType.INDEX;
        } else if (unit.contains(SOIL_MOISTURE)) {
            return UnitType.SOIL_MOISTURE;
        } else if (unit.contains(DEGREES)) {
            return UnitType.DEGREES;
        } else if (unit.contains(RADIANS)) {
            return UnitType.RADIANS;
        } else if (unit.equals(NANOSECONDS) || unit.contains("nanosecond")) {
            return UnitType.NANOSECONDS;
        } else if (unit.equals(BIT)) {
            return UnitType.BIT;
        } else {
            return UnitType.UNKNOWN;
        }
    }
}
