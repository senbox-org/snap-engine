/*
 * Copyright (C) 2014-2015 CS-SI (foss-contact@thor.si.c-s.fr)
 * Copyright (C) 2014-2015 CS-Romania (office@c-s.ro)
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

package org.esa.snap.engine_utilities.dataio.readers;

import org.esa.snap.engine_utilities.dataio.VirtualDirEx;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.SnapFileFilter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Base class for product reader plugins which follow the logic of checking consistency
 * of products using naming consistency rules.
 *
 * @see org.esa.snap.engine_utilities.dataio.readers.ProductContentEnforcer
 * @author Cosmin Cara
 */
public abstract class BaseProductReaderPlugIn implements ProductReaderPlugIn {

    private static final Logger logger = Logger.getLogger(BaseProductReaderPlugIn.class.getName());

    private static final int MAX_CACHED_ARCHIVES = 64;
    /**
     * Archive listings shared by all plug-ins probing the same input, keyed by path, size and modification time (so a
     * replaced archive is listed again). Bounded LRU; all access synchronized on the map.
     */
    private static final Map<String, String[]> CACHED_FILES = new LinkedHashMap<String, String[]>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String[]> eldest) {
            return size() > MAX_CACHED_ARCHIVES;
        }
    };

    protected final ProductContentEnforcer enforcer;
    private final Path colorPaletteFilePath;
    protected int folderDepth;

    protected BaseProductReaderPlugIn(String colorPaletteFilePathFromSources) {
        this.folderDepth = 1;
        String[] patternList = getMinimalPatternList();
        for (String pattern : patternList) {
            this.folderDepth = Math.max(this.folderDepth, pattern.split("\\[/").length - 1);
        }
        this.enforcer = ProductContentEnforcer.create(patternList, getExclusionPatternList());
        registerRGBProfile();

        if (StringUtils.isNullOrEmpty(colorPaletteFilePathFromSources)) {
            this.colorPaletteFilePath = null;
        } else {
            int index = colorPaletteFilePathFromSources.lastIndexOf("/");
            if (index >= 0) {
                index++;
            } else {
                index = 0;
            }
            String colorPaletteFileName = colorPaletteFilePathFromSources.substring(index);
            this.colorPaletteFilePath = SystemUtils.getAuxDataPath().resolve("color_palettes").resolve(colorPaletteFileName);
            if (!isNonEmptyFile(this.colorPaletteFilePath)) {   // an empty file is a leftover of an interrupted copy
                URL colorPaletteFileURLFromSources = getClass().getClassLoader().getResource(colorPaletteFilePathFromSources);
                if (colorPaletteFileURLFromSources == null) {
                    logger.log(Level.SEVERE, "The reader color palette file '" + colorPaletteFilePathFromSources + "' does not exist in the sources.");
                } else {
                    try {
                        copyAtomically(colorPaletteFileURLFromSources, this.colorPaletteFilePath);
                    } catch (IOException ex) {
                        logger.log(Level.SEVERE, String.format("Unable to copy the reader color palette '%s' from the sources.", colorPaletteFilePathFromSources), ex);
                    }
                }
            }
        }
    }

    private static boolean isNonEmptyFile(final Path path) {
        try {
            return Files.isRegularFile(path) && Files.size(path) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** copies to a temporary file next to the target and moves it into place: no partial file, also across JVMs */
    private static void copyAtomically(final URL source, final Path target) throws IOException {
        Files.createDirectories(target.getParent());
        // not Files.createTempFile: its owner-only permissions would stay on the copied file
        final Path tmp = File.createTempFile("cpy", ".part", target.getParent().toFile()).toPath();
        try {
            try (InputStream in = source.openStream()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public final Path getColorPaletteFilePath() {
        return this.colorPaletteFilePath;
    }

    public static Path convertInputToPath(Object input) {
        return AbstractProductReader.convertInputToPath(input);
    }

    /**
     * Never throws: any failure while probing the input means {@link DecodeQualification#UNABLE}.
     */
    @Override
    public DecodeQualification getDecodeQualification(Object input) {
        try {
            return computeDecodeQualification(input);
        } catch (Exception | LinkageError e) {
            // listing a malformed archive can throw runtime exceptions (e.g. invalid entry names)
            logger.log(Level.FINE, "Cannot qualify " + input + ": " + e);
            return DecodeQualification.UNABLE;
        }
    }

    private DecodeQualification computeDecodeQualification(Object input) throws IOException {
        final Path inputPath = convertInputToPath(input);
        if (inputPath == null) {
            return DecodeQualification.UNABLE;
        }
        final Pattern[] patternList = this.enforcer.getMinimalFilePatternList();
        String[] filteredFiles = null;
        try (VirtualDirEx virtualDir = VirtualDirEx.build(inputPath, false, true)) {
            if (virtualDir.isCompressed()) {
                // the selected file is an archive
                final String key = cacheKey(inputPath);
                String[] availableFiles;
                synchronized (CACHED_FILES) {
                    availableFiles = CACHED_FILES.get(key);
                }
                if (availableFiles == null) {
                    // list all the files without filters and apply the filters later
                    availableFiles = virtualDir.listAll();
                    if (availableFiles == null) {
                        return DecodeQualification.UNABLE;
                    }
                    synchronized (CACHED_FILES) {
                        CACHED_FILES.put(key, availableFiles);
                    }
                }
                // apply the reader plugin filters
                final List<String> filteredFileNames = new ArrayList<>();
                for (String availableFile : availableFiles) {
                    if (VirtualDirEx.matchFilters(availableFile, patternList)) {
                        filteredFileNames.add(availableFile);
                    }
                }
                filteredFiles = filteredFileNames.toArray(new String[0]);
            } else if (Files.isRegularFile(inputPath)) {
                boolean matches = Arrays.stream(patternList).anyMatch(p -> p.matcher(inputPath.getFileName().toString()).matches());
                if (matches) {
                    filteredFiles = virtualDir.listAll(patternList);
                }
            }
        }
        if (filteredFiles != null && filteredFiles.length >= patternList.length && this.enforcer.isConsistent(filteredFiles)) {
            return DecodeQualification.INTENDED;
        }
        return DecodeQualification.UNABLE;
    }

    private static String cacheKey(final Path path) {
        try {
            return path.toAbsolutePath() + "|" + Files.size(path) + "|" + Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return path.toAbsolutePath().toString();
        }
    }

    @Override
    public abstract Class[] getInputTypes();

    @Override
    public abstract ProductReader createReaderInstance();

    @Override
    public abstract String[] getFormatNames();

    @Override
    public abstract String[] getDefaultFileExtensions();

    @Override
    public abstract String getDescription(Locale locale);

    @Override
    public SnapFileFilter getProductFileFilter() {
        return new BaseProductFileFilter(this, folderDepth);
    }

    /**
     * Returns the minimal list of file patterns of a product.
     * @return  The list of regular expressions.
     */
    protected abstract String[] getMinimalPatternList();

    /**
     * Returns the exclusion list (i.e. anti-patterns) of a product.
     * @return  The list of regular expressions.
     */
    protected abstract String[] getExclusionPatternList();

    /**
     * Registers a RGB profile for the reader plugin.
     */
    protected abstract void registerRGBProfile();

    /**
     * Returns the list of files in a folder, up to the given depth of the folder,
     * using NIO API.
     *
     * @param parent    The parent folder
     * @param depth     The depth to look for files
     * @return The list of files
     * @throws IOException
     */
    static List<String> listFiles(File parent, int depth) throws IOException {
        if (parent == null)
            return null;
        List<String> files = new ArrayList<>();
        final Path parentPath = Paths.get(parent.getAbsolutePath());
        Files.walkFileTree(parentPath,
                EnumSet.noneOf(FileVisitOption.class),
                depth,
                new FileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        files.add(parentPath.relativize(file).toString());
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }
                });
        return files;
    }

    /**
     * Default implementation for a file filter using product naming rules.
     */
    private class BaseProductFileFilter extends SnapFileFilter {

        private final Map<File, Boolean> processed;
        private final int depth;

        public BaseProductFileFilter(BaseProductReaderPlugIn plugIn, int folderDepth) {
            super(plugIn.getFormatNames()[0], plugIn.getDefaultFileExtensions(), plugIn.getDescription(Locale.getDefault()));

            this.processed = new ConcurrentHashMap<>();   // JFileChooser calls accept from a background thread
            this.depth = folderDepth;
        }

        @Override
        public boolean accept(File file) {
            boolean shouldAccept = super.accept(file);
            if (shouldAccept && file.isFile() && !VirtualDirEx.isPackedFile(file.toPath())) {
                File folder = file.getParentFile();
                if (!processed.containsKey(folder)) {
                    try {
                        List<String> files = listFiles(folder, depth);
                        shouldAccept = enforcer.isConsistent(files);
                        processed.put(folder, shouldAccept);
                    } catch (IOException e) {
                        Logger.getLogger(BaseProductFileFilter.class.getName()).warning(e.getMessage());
                        shouldAccept = false;
                        processed.put(folder, false);
                    }
                } else {
                    shouldAccept = processed.get(folder);
                }
            }
            return shouldAccept;
        }
    }
}
