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
package org.esa.snap.landcover.dataio;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.ColorPaletteDef;
import org.esa.snap.core.datamodel.ImageInfo;
import org.esa.snap.core.datamodel.IndexCoding;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.ResourceInstaller;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.logging.Level;

/**
 * The <code>AbstractLandCoverModelDescriptor</code> offers a default implementation for the installFiles
 * method. It uses the properties values returned {@link #getArchiveUrl()} and {@link #getInstallDir()} methods
 * in order to download and install the model.
 */
public abstract class AbstractLandCoverModelDescriptor implements LandCoverModelDescriptor {

    protected String name;
    protected double NO_DATA_VALUE = -9999d;
    protected String unit = Unit.CLASS;
    protected File installDir = null;
    protected String remotePath = null;
    protected Path colourIndexFile = null;
    protected String metadataFileName = null;
    protected Path metadataSrcPath = null;
    protected boolean isInstalled = false;
    private final List<ColorPaletteDef.Point> colorPalettePoints = new ArrayList<>(50);

    protected AbstractLandCoverModelDescriptor() {
    }

    public String getName() {
        return name;
    }

    public int getNumXTiles() {
        return 0;
    }

    public int getNumYTiles() {
        return 0;
    }

    public double getNoDataValue() {
        return NO_DATA_VALUE;
    }

    @Override
    public String getUnit() {
        return unit;
    }

    @Override
    public int getDegreeRes() {
        return 0;
    }

    @Override
    public int getPixelRes() {
        return 0;
    }

    @Override
    public boolean isInstalled() {
        return isInstalled;
    }

    public URL getArchiveUrl() {
        try {
            return new URL(remotePath);
        } catch (Exception e) {
            return null;
        }
    }

    public File getInstallDir() {
        return installDir;
    }

    public boolean isInstalling() {
        return false;
    }

    public synchronized boolean installFiles() {
        installMetadata();

        if (installDir != null) {
            final File[] files = installDir.listFiles();
            isInstalled = files != null && files.length > 0;
        }
        return isInstalled;
    }

    /**
     * @return the colour palette of the classes, or null if the model has no colour index
     */
    public ImageInfo getImageInfo() {
        final List<ColorPaletteDef.Point> points = getColorPalettePoints();
        if (points.size() < 2) {
            return null;
        }
        return new ImageInfo(new ColorPaletteDef(points.toArray(new ColorPaletteDef.Point[0]), points.size()));
    }

    public int getDataType() {
        return ProductData.TYPE_INT16;
    }

    /**
     * @return the classes of the model, named after the model, or null if it has no colour index
     */
    public IndexCoding getIndexCoding() {
        final List<ColorPaletteDef.Point> points = getColorPalettePoints();
        if (points.isEmpty()) {
            return null;
        }
        final IndexCoding indexCoding = new IndexCoding(getIndexCodingName());
        for (ColorPaletteDef.Point p : points) {
            indexCoding.addIndex(p.getLabel(), (int) p.getSample(), "");
        }
        return indexCoding;
    }

    /** the name of the index coding: one per model, so two land cover bands of one product don't share a coding */
    protected String getIndexCodingName() {
        final String base = name == null ? "land_cover" : name.replaceAll("[^A-Za-z0-9_.\\-]", "_");
        return base + "_classes";
    }

    /** reads the colour index once; descriptors are shared, so this is synchronized */
    private synchronized List<ColorPaletteDef.Point> getColorPalettePoints() {
        if (colorPalettePoints.isEmpty() && colourIndexFile != null) {
            readColorIndex();
        }
        return colorPalettePoints;
    }

    private void readColorIndex() {
        final Properties prop = new Properties();
        try (Reader reader = Files.newBufferedReader(colourIndexFile, StandardCharsets.ISO_8859_1)) {
            prop.load(reader);
        } catch (IOException e) {
            SystemUtils.LOG.log(Level.WARNING, "Unable to read color file " + colourIndexFile, e);
            return;
        }

        final List<ColorPaletteDef.Point> points = new ArrayList<>(prop.size());
        for (String key : prop.stringPropertyNames()) {
            try {
                final int value = Integer.parseInt(key.trim());
                final String str = prop.getProperty(key);
                final int c = str.indexOf("Color(");
                final int c2 = str.lastIndexOf(')');
                if (c < 0 || c2 < c) {
                    throw new IllegalArgumentException("no Color(r, g, b)");
                }
                final String name = StringUtils.padNum(value, 4, ' ') + ' ' + str.substring(0, c).trim();
                final Color col = StringUtils.parseColor(str.substring(c + 6, c2));
                points.add(new ColorPaletteDef.Point(value, col, name));
            } catch (Exception e) {
                SystemUtils.LOG.warning("Ignoring entry '" + key + "' of color file " + colourIndexFile + ": " + e.getMessage());
            }
        }
        points.sort(Comparator.comparingDouble(ColorPaletteDef.Point::getSample));
        colorPalettePoints.addAll(points);
    }

    protected void installMetadata() {
        try {
            if (metadataFileName != null) {
                final File file = new File(installDir, metadataFileName);
                if (file.exists())
                    return;

                final ResourceInstaller resourceInstaller = new ResourceInstaller(metadataSrcPath, installDir.toPath());
                resourceInstaller.install(".*", ProgressMonitor.NULL);
            }
        } catch (Exception e) {
            SystemUtils.LOG.log(Level.WARNING, "Unable to install land cover metadata into " + installDir, e);
        }
    }
}
