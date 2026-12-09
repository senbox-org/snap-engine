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

import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.jdom2.Attribute;
import org.jdom2.Document;
import org.jdom2.Element;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;

/**
 * Created by IntelliJ IDEA.
 * User: lveci
 * Date: Aug 12, 2008
 * To change this template use File | Settings | File Templates.
 */
public final class AbstractMetadataIO {

    private final static String TPG = "tie-point-grids";
    private final static String NAME = "name";
    private final static String TYPE = "type";
    private final static String VALUE = "value";
    private final static String ATTRIB = "attrib";

    public static boolean loadExternalMetadata(final Product product, final MetadataElement absRoot,
                                               final File productFile) throws IOException {
        // load metadata xml file if found
        final String metadataStr = FileUtils.exchangeExtension(productFile.getAbsolutePath(), ".xml");
        File metadataFile = new File(metadataStr);
        if (metadataFile.exists() && AbstractMetadataIO.Load(product, absRoot, metadataFile)) {
            return true;
        } else {
            metadataFile = new File(productFile.getParentFile(), "metadata.xml");
            return metadataFile.exists() && AbstractMetadataIO.Load(product, absRoot, metadataFile);
        }
    }

    public static void saveExternalMetadata(final Product product, final MetadataElement absRoot, final File productFile) {
        final String metadataStr = FileUtils.exchangeExtension(productFile.getAbsolutePath(), ".xml");
        final File metadataFile = new File(metadataStr);
        try {
            AbstractMetadataIO.Save(product, absRoot, metadataFile);
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to save metadata file " + metadataFile +": "+ e.getMessage());
        }
    }

    public static void Save(final Product product, final MetadataElement metadataElem, final File metadataFile) throws IOException {

        final Element root = new Element("Metadata");
        final Document doc = new Document(root);

        if (metadataElem != null) {
            final Element AbstractedMetadataElem = new Element(AbstractMetadata.ABSTRACT_METADATA_ROOT);
            root.addContent(AbstractedMetadataElem);
            XMLSupport.metadataElementToDOMElement(metadataElem, AbstractedMetadataElem);
        }
        if (product != null && product.getTiePointGrids().length > 0) {
            final Element tiePointGridsElem = new Element(TPG);
            root.addContent(tiePointGridsElem);
            writeTiePointGrids(product, tiePointGridsElem);
        }

        XMLSupport.SaveXML(doc, metadataFile.getAbsoluteFile().toString());
    }

    public static boolean Load(final Product product, final MetadataElement metadataElem, final File metadataFile)
            throws IOException {

        Document doc;
        try {
            doc = XMLSupport.LoadXML(metadataFile.getAbsolutePath());
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to load metadata file " + metadataFile + ": " + e.getMessage());
            return false;
        }

        final Element root = doc.getRootElement();
        final List elements = root.getContent();
        for (Object o : elements) {
            if (o instanceof Element) {
                final Element elem = (Element) o;
                if (elem.getName().equals(AbstractMetadata.ABSTRACT_METADATA_ROOT))
                    findAbstractedMetadata(elem.getContent(), metadataElem);
                else if (elem.getName().equals(AbstractMetadata.ORIGINAL_PRODUCT_METADATA)) {
                    if (product != null && metadataElem != product.getMetadataRoot()) {
                        // loading into the abstracted metadata: give the original metadata its own root (merging it
                        // into the abstracted metadata mixed and overwrote same-named entries)
                        findAbstractedMetadata(unwrapOriginalProductMetadata(elem).getContent(),
                                               AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot()));
                    } else {
                        // loading into the metadata root: the file carries the Original_Product_Metadata element
                        // itself inside this section, as for the abstracted metadata
                        findAbstractedMetadata(elem.getContent(), metadataElem);
                    }
                } else if (elem.getName().equals(TPG))
                    parseTiePointGrids(product, elem);
            }
        }
        return true;
    }

    /**
     * The original metadata section comes in two layouts in files written by other tools: flat (the section holds the
     * original metadata) or nested once more ({@code <Original_Product_Metadata><Original_Product_Metadata>...}).
     * Returns the element whose content is the original metadata itself, for both. ({@link #Save} never writes this
     * section: it writes the given element and the tie-point grids only.)
     */
    private static Element unwrapOriginalProductMetadata(final Element section) {
        Element only = null;
        for (Object o : section.getContent()) {
            if (o instanceof Element) {
                if (only != null) {
                    return section;   // more than one child: the flat layout
                }
                only = (Element) o;
            }
        }
        return only != null && only.getName().equals(AbstractMetadata.ORIGINAL_PRODUCT_METADATA) ? only : section;
    }

    public static boolean Load(final Product product, final MetadataElement metadataElem, final File metadataFile,
                               final String elementName) throws IOException {

        Document doc;
        try {
            doc = XMLSupport.LoadXML(metadataFile.getAbsolutePath());
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to load metadata file " + metadataFile + ": " + e.getMessage());
            return false;
        }

        final Element root = doc.getRootElement();
        final List elements = root.getContent();
        for (Object o : elements) {
            if (o instanceof Element) {
                final Element elem = (Element) o;
                if (elem.getName().equals(elementName))
                    findAbstractedMetadata(elem.getContent(), metadataElem);
                else if (elem.getName().equals(TPG))
                    parseTiePointGrids(product, elem);
            }
        }
        return true;
    }

    private static void findAbstractedMetadata(final List domChildren, final MetadataElement metadataElem) {
        for (Object aChild : domChildren) {
            if (aChild instanceof Element) {
                final Element child = (Element) aChild;
                final String childName = child.getName();
                if (child.getContentSize() > 0) {
                    MetadataElement subElem = metadataElem.getElement(childName);
                    if (subElem == null) {
                        subElem = new MetadataElement(childName);
                        metadataElem.addElement(subElem);
                    }
                    findAbstractedMetadata(child.getContent(), subElem);
                } else if (childName.equals(ATTRIB)) {
                    loadAttribute(child, metadataElem);
                }
            }
        }
    }

    /**
     * Loads one attribute; a value that cannot be read is logged and skipped, so one bad entry does not abort the
     * whole load.
     */
    private static void loadAttribute(final Element domElem, final MetadataElement rootElem) {
        try {
            loadAttributeOrThrow(domElem, rootElem);
        } catch (RuntimeException e) {
            SystemUtils.LOG.warning("Skipping metadata attribute " + domElem.getAttributeValue(NAME) + " = '"
                                            + domElem.getAttributeValue(VALUE) + "': " + e.getMessage());
        }
    }

    private static void loadAttributeOrThrow(final Element domElem, final MetadataElement rootElem) {

        final Attribute nameAttrib = domElem.getAttribute(NAME);
        if (nameAttrib == null) return;

        final String name = nameAttrib.getValue();
        if (name == null) return;

        final Attribute valueAttrib = domElem.getAttribute(VALUE);
        if (valueAttrib == null) return;

        final Attribute typeAttrib = domElem.getAttribute(TYPE);
        Integer typeFromFile = null;
        if (typeAttrib != null) {
            try {
                typeFromFile = Integer.parseInt(typeAttrib.getValue().trim());
            } catch (NumberFormatException e) {
                SystemUtils.LOG.warning("Metadata attribute " + name + " has an invalid type '" + typeAttrib.getValue() + "'");
            }
        }
        final boolean utcInFile = typeFromFile != null && typeFromFile == ProductData.TYPE_UTC;
        final String value = valueAttrib.getValue() == null ? "" : valueAttrib.getValue();

        MetadataAttribute metaAttrib = rootElem.getAttribute(name);
        if (metaAttrib == null) {
            if (typeFromFile == null) {
                return;
            }
            if (utcInFile) {
                metaAttrib = new MetadataAttribute(name, ProductData.TYPE_UTC);
            } else if (typeFromFile == ProductData.TYPE_ASCII) {
                metaAttrib = new MetadataAttribute(name, ProductData.TYPE_ASCII);
            } else {
                // arrays are written as comma separated values
                metaAttrib = new MetadataAttribute(name, typeFromFile, Math.max(1, splitValues(value).length));
            }
            rootElem.addAttribute(metaAttrib);
        }

        final ProductData data = metaAttrib.getData();
        if (data instanceof ProductData.ASCII) {
            data.setElems(value.isEmpty() ? " " : value);
        } else if (data instanceof ProductData.UTC || utcInFile) {
            data.setElems(AbstractMetadata.parseUTC(value).getArray());
        } else if (metaAttrib.getDataType() == ProductData.TYPE_INT8 && typeFromFile != null
                && typeFromFile == ProductData.TYPE_ASCII) {
            data.setElems(value);
        } else {
            final String[] values = splitValues(value);
            if (values.length != data.getNumElems()) {
                throw new IllegalArgumentException("expected " + data.getNumElems() + " value(s), found " + values.length);
            }
            for (int i = 0; i < values.length; i++) {
                // also accepts "1.0" or values beyond the int range for integer types
                data.setElemDoubleAt(i, Double.parseDouble(values[i]));
            }
        }

        final Attribute unitAttrib = domElem.getAttribute("unit");
        final Attribute descAttrib = domElem.getAttribute("desc");

        if (descAttrib != null)
            metaAttrib.setDescription(descAttrib.getValue());
        if (unitAttrib != null)
            metaAttrib.setUnit(unitAttrib.getValue());
    }

    private static String[] splitValues(final String value) {
        final String v = value.trim();
        if (v.isEmpty()) {
            return new String[0];
        }
        final String[] parts = v.split(",");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].trim();
        }
        return parts;
    }

    private static void parseTiePointGrids(final Product product, final Element tpgElem) throws IOException {
        if (product == null) {
            return;
        }
        final List<String> added = new ArrayList<>();
        final List tpgElements = tpgElem.getContent();
        for (Object o : tpgElements) {
            if (!(o instanceof Element)) continue;

            final Element elem = (Element) o;
            final String name = elem.getName();
            final List content = elem.getContent();
            final List<Float> valueList = new ArrayList<>();
            int columnCount = 0;
            int rowCount = 0;
            for (Object row : content) {
                if (!(row instanceof Element)) continue;
                final Element rowElem = (Element) row;
                final Attribute value = rowElem.getAttribute("value");
                if (value == null) {
                    throw new IOException("Metadata for tie-point-grid " + name + " has a row without values");
                }

                int columns = parseTiePointGirdRow(value.getValue(), valueList);
                if (columnCount == 0)
                    columnCount = columns;
                else if (columnCount != columns)
                    throw new IOException("Metadata for tie-point-grid " + name + " has incorrect number of columns");
                ++rowCount;
            }

            if (columnCount < 2 || rowCount < 2) {
                SystemUtils.LOG.warning("Ignoring tie-point-grid " + name + ": " + columnCount + " x " + rowCount);
                continue;
            }
            if (addTiePointGrid(product, name, valueList, columnCount, rowCount)) {
                added.add(name);
            }
        }

        // update GeoCoding, only when this file brought the latitude/longitude grids
        if (!added.isEmpty()) {
            setGeoCoding(product, added);
        }
    }

    private static void setGeoCoding(final Product product, final List<String> addedGrids) {
        TiePointGrid latGrid = product.getTiePointGrid(OperatorUtils.TPG_LATITUDE);
        TiePointGrid lonGrid = product.getTiePointGrid(OperatorUtils.TPG_LONGITUDE);
        if (latGrid == null || lonGrid == null) {
            for (String name : addedGrids) {
                final String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (latGrid == null && (lower.equals("lat") || lower.startsWith("lat"))) {
                    latGrid = product.getTiePointGrid(name);
                } else if (lonGrid == null && (lower.equals("lon") || lower.startsWith("lon"))) {
                    lonGrid = product.getTiePointGrid(name);
                }
            }
        }
        if (latGrid == null || lonGrid == null
                || !(addedGrids.contains(latGrid.getName()) || addedGrids.contains(lonGrid.getName()))) {
            return;
        }
        if (latGrid != null && lonGrid != null) {
            final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);

            product.setSceneGeoCoding(tpGeoCoding);
        }
    }

    private static int parseTiePointGirdRow(final String line, final List<Float> valueList) {
        final StringTokenizer tokenizer = new StringTokenizer(line, ",");
        int tokenCount = 0;
        while (tokenizer.hasMoreTokens()) {
            valueList.add(Float.parseFloat(tokenizer.nextToken()));
            ++tokenCount;
        }
        return tokenCount;
    }

    private static boolean addTiePointGrid(final Product product, final String name, final List<Float> valueList,
                                           final int inputWidth, final int inputHeight) {
        if (product.getTiePointGrid(name) != null)
            return false;

        int gridWidth = inputWidth;
        int gridHeight = inputHeight;
        if (gridWidth < 5)
            gridWidth *= 5;
        if (gridHeight < 5)
            gridHeight *= 5;

        final double subSamplingX = (double) product.getSceneRasterWidth() / (gridWidth - 1);
        final double subSamplingY = (double) product.getSceneRasterHeight() / (gridHeight - 1);

        final float[] inPoints = new float[valueList.size()];
        final float[] outPoints = new float[gridWidth * gridHeight];
        int i = 0;
        for (Float val : valueList) {
            inPoints[i++] = val;
        }

        ReaderUtils.createFineTiePointGrid(inputWidth, inputHeight, gridWidth, gridHeight, inPoints, outPoints);

        final TiePointGrid newTPG = new TiePointGrid(name, gridWidth, gridHeight, 0, 0,
                                                     subSamplingX, subSamplingY, outPoints);

        product.addTiePointGrid(newTPG);
        return true;
    }

    private static void writeTiePointGrids(final Product product, final Element root) {
        final TiePointGrid[] grids = product.getTiePointGrids();

        for (TiePointGrid g : grids) {
            final Element gridElem = new Element(g.getName());
            root.addContent(gridElem);

            final String unit = g.getUnit();
            final String desc = g.getDescription();
            gridElem.setAttribute("unit", unit == null ? "" : unit);
            gridElem.setAttribute("desc", desc == null ? "" : desc);

            final int width = g.getGridWidth();
            final int height = g.getGridHeight();
            final float[] tiePoints = g.getTiePoints();
            int index = 0;
            for (int r = 0; r < height; ++r) {
                final Element rowElem = new Element("row");
                gridElem.addContent(rowElem);

                final StringBuilder valueStrBld = new StringBuilder();
                for (int c = 0; c < width; ++c) {
                    valueStrBld.append(tiePoints[index++]);
                    if (c < width - 1)
                        valueStrBld.append(',');
                }

                rowElem.setAttribute("value", valueStrBld.toString());
            }
        }
    }

    /**
     * Add metadata from an XML file into the Metadata of the product
     *
     * @param xmlRoot      root element of xml file
     * @param metadataRoot MetadataElement to place it into
     */
    public static void AddXMLMetadata(final Element xmlRoot, final MetadataElement metadataRoot) {

        final String rootName = xmlRoot.getName();
        final boolean rootChildrenEmpty = xmlRoot.getChildren().isEmpty();
        if (rootChildrenEmpty && xmlRoot.getAttributes().isEmpty()) {
            if (!xmlRoot.getValue().isEmpty()) {
                addAttribute(metadataRoot, rootName, xmlRoot.getValue());
            }
        } else if (rootChildrenEmpty) {
            final MetadataElement metaElem = new MetadataElement(rootName);

            if (!xmlRoot.getValue().isEmpty())
                addAttribute(metaElem, rootName, xmlRoot.getValue());

            final List<Attribute> xmlAttribs = xmlRoot.getAttributes();
            for (Attribute aChild : xmlAttribs) {
                addAttribute(metaElem, aChild.getName(), aChild.getValue());
            }

            metadataRoot.addElement(metaElem);
        } else {
            final MetadataElement metaElem = new MetadataElement(rootName);

            final List children = xmlRoot.getContent();
            for (Object aChild : children) {
                if (aChild instanceof Element) {
                    AddXMLMetadata((Element) aChild, metaElem);
                } else if (aChild instanceof Attribute) {
                    final Attribute childAtrrib = (Attribute) aChild;
                    addAttribute(metaElem, childAtrrib.getName(), childAtrrib.getValue());
                }
            }

            final List<Attribute> xmlAttribs = xmlRoot.getAttributes();
            for (Attribute aChild : xmlAttribs) {
                addAttribute(metaElem, aChild.getName(), aChild.getValue());
            }

            metadataRoot.addElement(metaElem);
        }
    }

    private static void addAttribute(final MetadataElement meta, final String name, String value) {
        try {
            final MetadataAttribute attribute = new MetadataAttribute(name, ProductData.TYPE_ASCII, 1);
            if (value.isEmpty())
                value = " ";
            attribute.getData().setElems(value);
            meta.addAttribute(attribute);
        } catch (Exception e) {
            SystemUtils.LOG.warning("Unable to add metadata attribute " + name + " = '" + value + "': " + e.getMessage());
        }
    }
}
