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

package org.esa.snap.engine_utilities.util;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Created by kraftek on 11/9/2015.
 */
public class PathUtils {

    public static Path get(File basePath, String...relatives) {
        if (relatives == null || relatives.length == 0) {
            return basePath.toPath();
        }
        return Paths.get(basePath.getAbsolutePath(), relatives);
    }

    public static Path get(Path basePath, String...relatives) {
        if (relatives == null || relatives.length == 0) {
            return basePath;
        }
        return Paths.get(basePath.toAbsolutePath().toString(), relatives);
    }

    /**
     * Returns the list of files in a folder using NIO API.
     *
     * @param basePath    The parent folder
     * @return The list of files
     * @throws IOException
     */
    public static List<Path> listFiles(Path basePath) throws IOException {
        return listFiles(basePath, 1);
    }

    /**
     * Returns the list of files in a folder, up to the given depth of the folder,
     * using NIO API.
     *
     * @param basePath    The parent folder
     * @param depth     The depth to look for files
     * @return The list of files
     * @throws IOException
     */
    public static List<Path> listFiles(Path basePath, int depth) throws IOException {
        if (basePath == null)
            return null;
        depth = depth <= 0 ? 255 : depth;
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(basePath,
                EnumSet.noneOf(FileVisitOption.class),
                depth,
                new FileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        files.add(file);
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

    public static String[] list(Path basePath) throws IOException {
        if (basePath == null)
            return null;
        List<String> files = new ArrayList<>();
        Files.walkFileTree(basePath,
                EnumSet.noneOf(FileVisitOption.class),
                1,
                new FileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        files.add(file.toAbsolutePath().toString());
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
        return files.toArray(new String[files.size()]);
    }

    public static String getFileNameWithoutExtension(Path path) {
        if (path == null || path.getFileName() == null || Files.isDirectory(path)) {
            return null;
        }
        String fileName = path.getFileName().toString();
        final int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /**
     * Resolves an archive entry name (zip, tar, ...) against an extraction directory and guarantees that the result
     * stays inside that directory ("Zip Slip" protection). Both '/' and '\\' are treated as separators.
     *
     * @param base      the extraction directory
     * @param entryName the entry name as stored in the archive
     * @return the normalised absolute path of the entry inside {@code base}
     * @throws IOException if the name is empty, absolute, carries a drive letter, or escapes {@code base}
     */
    public static Path resolveWithin(final Path base, final String entryName) throws IOException {
        if (base == null) {
            throw new IllegalArgumentException("base is null");
        }
        if (entryName == null || entryName.isEmpty()) {
            throw new IOException("Archive entry has an empty name");
        }
        final String name = entryName.replace('\\', '/');
        if (name.startsWith("/") || (name.length() > 1 && name.charAt(1) == ':') || name.indexOf('\0') >= 0) {
            throw new IOException("Archive entry has an absolute path: " + entryName);
        }
        final Path normalizedBase = base.toAbsolutePath().normalize();
        final Path resolved;
        try {
            resolved = normalizedBase.resolve(name).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            // e.g. "a:b" or '<' on Windows: an IOException like every other unusable entry name
            throw new IOException("Archive entry has a name that is not valid here: " + entryName, e);
        }
        if (!resolved.startsWith(normalizedBase)) {
            throw new IOException("Archive entry escapes the extraction directory: " + entryName);
        }
        return resolved;
    }

}
