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
package org.esa.snap.engine_utilities.util;

import org.esa.snap.core.util.ResourceInstaller;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.TreeCopier;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Properties;

/**
 * Look up paths to resources
 */
public final class ResourceUtils {

    /**
     * Deletes a file or a folder tree. Symbolic links (and Windows junctions) are deleted, not followed: the old
     * implementation used File.isDirectory, which follows links, and so deleted the contents of the link target.
     */
    public static void deleteFile(final File file) {
        final Path root = file.toPath();
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    deleteQuietly(f);   // also a link (the walk does not follow links)
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path f, IOException exc) {
                    SystemUtils.LOG.warning("Could not delete " + f + ": " + exc.getMessage());
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (attrs.isOther() || (attrs.isSymbolicLink())) {
                        deleteQuietly(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    deleteQuietly(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            SystemUtils.LOG.warning("Could not delete " + file + ": " + e.getMessage());
        }
    }

    /** a file that cannot be deleted (e.g. locked on Windows) is logged; the rest of the tree is still deleted */
    private static void deleteQuietly(final Path path) {
        try {
            Files.delete(path);
        } catch (IOException e) {
            SystemUtils.LOG.warning("Could not delete " + path + ": " + e);
        }
    }

    /**
     * Loads properties from a file path (absolute, or relative to the working directory) or, when there is no such
     * file, from a resource of this module. (An absolute path used to be resolved inside the module jar, so external
     * files - e.g. the Supervised Wishart training set - could not be loaded in an installed SNAP.)
     */
    public static Properties loadProperties(final String filename) throws IOException {
        final Path file;
        try {
            file = java.nio.file.Paths.get(filename);
        } catch (java.nio.file.InvalidPathException e) {
            throw new IOException("Invalid path " + filename, e);
        }
        if (Files.isRegularFile(file)) {
            try (final InputStream in = Files.newInputStream(file)) {
                return loadProperties(in);
            }
        }
        try (final InputStream dbPropInputStream = getResourceAsStream(filename, ResourceUtils.class)) {
            return loadProperties(dbPropInputStream);
        }
    }

    /**
     * @throws IOException if the stream cannot be read (it used to be printed and an empty set returned)
     */
    public static Properties loadProperties(final InputStream dbPropInputStream) throws IOException {
        final Properties dbProperties = new Properties();
        dbProperties.load(dbPropInputStream);
        return dbProperties;
    }

    public static InputStream getResourceAsStream(final String filename, final Class theClass) throws IOException {
        final Path basePath = ResourceInstaller.findModuleCodeBasePath(theClass);
        return Files.newInputStream(basePath.resolve(filename));
    }

    public static File getReportFolder() {
        final File reportFolder = new File(SystemUtils.getApplicationDataDir(true) + File.separator + "var" + File.separator + "log");
        if (!reportFolder.exists()) {
            if(!reportFolder.mkdirs()) {
                SystemUtils.LOG.severe("Unable to create folders in "+reportFolder);
            }
        }
        return reportFolder;
    }

    public static Path getGraphFolder(final String subFolder) {
        return SystemUtils.getApplicationDataDir().toPath().resolve("graphs").resolve(subFolder);
    }

    public static File getResFolder() {
        return new File(SystemUtils.getApplicationHomeDir(), "resource");
    }

    public static void installGraphs(final Class callingClass, final String path) {
        installFiles(callingClass, path, getGraphFolder(""));
    }

    public static void installFiles(final Class callingClass, final String srcResPath, final Path dstPath) {
        final Path moduleBasePath = ResourceInstaller.findModuleCodeBasePath(callingClass);
        final Path srcGraphPath = moduleBasePath.resolve(srcResPath);

        try {
            if (!Files.exists(dstPath)) {
                Files.createDirectories(dstPath);
            }
            TreeCopier.copy(srcGraphPath, dstPath);
        } catch (IOException e) {
            SystemUtils.LOG.severe("Unable to install files "+srcGraphPath+" to "+dstPath+' '+e.getMessage());
        }
    }

    /**
     * Sorts directories before files, otherwise alphabetically ignoring case. Each file is checked once (the
     * comparator used to query the file system on every comparison).
     */
    public static void sortFileList(final File[] filelist) {
        final java.util.Map<File, Boolean> isDir = new java.util.HashMap<>(filelist.length * 2);
        for (File f : filelist) {
            isDir.put(f, f.isDirectory());
        }
        Arrays.sort(filelist, Comparator.<File, Boolean>comparing(f -> !isDir.get(f))
                .thenComparing(File::getName, String.CASE_INSENSITIVE_ORDER));
    }
}
