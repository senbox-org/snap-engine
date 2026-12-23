package org.esa.snap.engine_utilities.dataio;

import com.bc.ceres.core.VirtualDir;
import com.bc.ceres.util.CleanUpState;
import com.bc.ceres.util.CleanerRegistry;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarUtils;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.lang3.ArrayUtils;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.commons.FilePath;
import org.esa.snap.engine_utilities.commons.FilePathInputStream;
import org.esa.snap.engine_utilities.util.ExtractionLimits;
import org.esa.snap.engine_utilities.util.PathUtils;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Implementation of a virtual directory representing the contents of a tar, tar.gz, tar.bz2 or a single
 * gzip-compressed file. (xz needs a library that is not on SNAP's class path; such archives are reported as not
 * decompressible.)
 * <p>
 * The archive is extracted to a temporary folder on first access to a file. Every entry is confined to that folder
 * (entries with {@code ..} or absolute names are rejected). Symbolic-link entries are skipped; hard-link entries are
 * extracted as copies of their target. Extraction is all-or-nothing: on failure nothing is published, and the next
 * access tries again. Total size and entry count are limited by {@link ExtractionLimits}.
 * <p>
 * Instances are thread-safe.
 */
public class VirtualDirTgz extends VirtualDirEx {

    private static final int TRANSFER_BUFFER_SIZE = 1024 * 1024;
    private static final int TAR_HEADER_SIZE = 512;
    /** on Windows: these characters, and blanks at the end of a name */
    private static final Pattern INVALID_CHARACTERS = Pattern.compile("[<>:\"|?*\\x00-\\x1f]| (?= *(/|$))");

    private final Path archiveFile;
    private final VirtualDirTgzState state;

    /** entry name (without trailing '/') -> is directory; null until listed */
    private Map<String, Boolean> entryIndex;

    public VirtualDirTgz(File tgz) {
        if (tgz == null) {
            throw new IllegalArgumentException("Input file shall not be null");
        }
        archiveFile = tgz.toPath();
        state = new VirtualDirTgzState();
        CleanerRegistry.getInstance().register(this, state);
    }

    public VirtualDirTgz(Path tgz) {
        if (tgz == null) {
            throw new IllegalArgumentException("Input file shall not be null");
        }
        archiveFile = tgz;
        state = new VirtualDirTgzState();
        CleanerRegistry.getInstance().register(this, state);
    }

    public static boolean isTgz(String filename) {
        final String lowerCaseFilename = filename.toLowerCase(Locale.ROOT);
        return lowerCaseFilename.endsWith(".tgz") || lowerCaseFilename.endsWith(".tar.gz");
    }

    public static boolean isTbz(String filename) {
        final String lcName = filename.toLowerCase(Locale.ROOT);
        return lcName.endsWith(".tar.bz") || lcName.endsWith(".tbz") ||
                lcName.endsWith(".tar.bz2") || lcName.endsWith(".tbz2");
    }


    @Override
    public String getBasePath() {
        return archiveFile.toFile().getPath();
    }

    @Override
    public File getBaseFile() {
        return archiveFile.toFile();
    }

    @Override
    public Path buildPath(String first, String... more) {
        FileSystem fileSystem = archiveFile.getFileSystem();
        return fileSystem.getPath(first, more);
    }

    @Override
    public String getFileSystemSeparator() {
        FileSystem fileSystem = archiveFile.getFileSystem();
        return fileSystem.getSeparator();
    }

    @Override
    public FilePathInputStream getInputStream(String childRelativePath) throws IOException {
        Path file = getFile(childRelativePath).toPath();
        InputStream inputStream = Files.newInputStream(file);
        BufferedInputStream bufferedInputStream = new BufferedInputStream(inputStream);
        return new FilePathInputStream(file, bufferedInputStream, null);
    }

    @Override
    public FilePath getFilePath(String childRelativePath) throws IOException {
        Path file = getFile(childRelativePath).toPath();
        return new FilePath(file, null);
    }

    @Override
    public File getFile(String childRelativePath) throws IOException {
        ensureUnpacked(null);
        final File extractDir;
        final Map<String, File> locationMap;
        synchronized (state) {
            extractDir = state.extractDir;
            locationMap = state.locationMap;
        }
        if (extractDir == null) {
            throw new IOException("Virtual directory " + archiveFile + " has been closed");
        }
        final String key = normalizeEntryName(childRelativePath);
        final File fromMapping = locationMap.get(key);
        if (fromMapping != null) {
            return fromMapping;
        }
        if (key.isEmpty()) {
            return extractDir;
        }
        final File file = resolveEntry(extractDir.toPath(), key).toFile();
        if (!(file.isFile() || file.isDirectory())) {
            throw new FileNotFoundException("The path '" + childRelativePath + "' does not exist in the folder '" + extractDir.getAbsolutePath() + "'.");
        }
        return file;
    }

    @Override
    public String[] list(String path) throws IOException {
        final File file = getFile(path);
        return file.list();
    }

    @Override
    public String[] listAllFiles() throws IOException {
        final List<String> names = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : getEntryIndex().entrySet()) {
            if (!e.getValue()) {
                names.add(e.getKey());
            }
        }
        return names.toArray(new String[0]);
    }

    /**
     * @return true if the archive holds a file or directory of that name (the archive itself for "" or null)
     */
    public boolean exists(String s) {
        if (!Files.exists(archiveFile)) {
            return false;
        }
        final String key = normalizeEntryName(s);
        if (key.isEmpty()) {
            return true;
        }
        try {
            final Map<String, Boolean> index = getEntryIndex();
            if (index.containsKey(key)) {
                return true;
            }
            final String dirPrefix = key + '/';
            for (String name : index.keySet()) {
                if (name.startsWith(dirPrefix)) {
                    return true; // implicit directory
                }
            }
            return false;
        } catch (IOException e) {
            SystemUtils.LOG.log(Level.WARNING, "Unable to read " + archiveFile, e);
            return false;
        }
    }

    @Override
    public void close() {
        CleanerRegistry.getInstance().cleanup(this);
    }

    @Override
    public boolean isCompressed() {
        final String fileName = archiveFile.getFileName().toString();
        return isTgz(fileName) || isTbz(fileName) || isGz(fileName);
    }

    @Override
    public boolean isArchive() {
        return true;
    }

    @Override
    public File getTempDir() {
        synchronized (state) {
            return state.extractDir;
        }
    }

    @Override
    public Path makeLocalTempFolder() throws IOException {
        synchronized (state) {
            if (state.closed) {
                throw new IOException("Virtual directory " + archiveFile + " has been closed");
            }
            if (state.extractDir == null) {
                state.extractDir = VirtualDir.createUniqueTempDir();
                state.ownsExtractDir = true;
            }
            return state.extractDir.toPath();
        }
    }

    /**
     * Extracts the archive, once.
     *
     * @param unpackFolder folder to extract into, or null for a new temporary folder. A folder passed in is
     *                     <b>not</b> deleted when this instance is closed; a temporary folder is.
     */
    public void ensureUnpacked(File unpackFolder) throws IOException {
        synchronized (state) {
            if (state.closed) {
                // extracting again would create a temporary folder that nothing deletes any more
                throw new IOException("Virtual directory " + archiveFile + " has been closed");
            }
            if (state.unpacked) {
                return;
            }
            final boolean useExisting = state.extractDir != null;
            final File target;
            final boolean owns;
            if (useExisting) {
                target = state.extractDir;
                owns = state.ownsExtractDir;
            } else if (unpackFolder != null) {
                Files.createDirectories(unpackFolder.toPath());
                target = unpackFolder;
                owns = false;
            } else {
                target = VirtualDir.createUniqueTempDir();
                owns = true;
            }
            final Map<String, File> locationMap = new HashMap<>();
            try {
                extractTo(target, locationMap);
            } catch (IOException | RuntimeException e) {
                if (owns && !useExisting) {
                    FileUtils.deleteTree(target);
                }
                throw e;
            }
            state.extractDir = target;
            state.ownsExtractDir = owns;
            state.locationMap = locationMap;
            state.unpacked = true;
        }
    }

    private void extractTo(final File extractDir, final Map<String, File> locationMap) throws IOException {
        final ExtractionLimits limits = ExtractionLimits.fromSystemProperties();
        final Path base = extractDir.toPath();
        final byte[] data = new byte[TRANSFER_BUFFER_SIZE];
        try (ArchiveReader reader = openArchive()) {
            if (reader.singleFileName != null) {
                final File targetFile = resolveTarget(base, reader.singleFileName);
                limits.addEntry(reader.singleFileName);
                copy(reader.stream, targetFile.toPath(), data, limits);
                locationMap.put(reader.singleFileName, targetFile);
                return;
            }
            final TarArchiveInputStream tarStream = reader.tar;
            final Map<File, String> entryOfFile = new HashMap<>();
            TarArchiveEntry entry;
            while ((entry = tarStream.getNextEntry()) != null) {
                final String entryName = normalizeEntryName(entry.getName());
                limits.addEntry(entryName);
                if (entryName.isEmpty()) {
                    continue;
                }
                if (entry.isDirectory()) {
                    final File dir = resolveTarget(base, entryName);
                    ensureDirectory(dir, extractDir);
                    continue;
                }
                if (entry.isSymbolicLink()) {
                    SystemUtils.LOG.fine("Skipping symbolic link " + entryName + " -> " + entry.getLinkName() + " in " + archiveFile);
                    continue;
                }
                final File targetFile = uniqueTarget(resolveTarget(base, entryName), entryName, entryOfFile);
                if (entry.isLink()) {
                    // hard link: copy the target, which must already have been extracted from this archive
                    final File linkTarget = locationMap.get(normalizeEntryName(entry.getLinkName()));
                    if (linkTarget == null || !linkTarget.isFile()) {
                        SystemUtils.LOG.warning("Skipping hard link " + entryName + " to missing entry " + entry.getLinkName() + " in " + archiveFile);
                        continue;
                    }
                    limits.addBytes(linkTarget.length());
                    Files.copy(linkTarget.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    copy(tarStream, targetFile.toPath(), data, limits);
                }
                locationMap.put(entryName, targetFile);
            }
        }
    }

    private File resolveTarget(final Path base, final String entryName) throws IOException {
        final Path resolved = resolveEntry(base, entryName);
        final File parent = resolved.toFile().getParentFile();
        final File ensuredParent = ensureDirectory(parent, base.toFile());
        return new File(ensuredParent, resolved.getFileName().toString());
    }

    /**
     * Different entries can come to the same file once invalid characters are replaced: the later one gets a number
     * appended (it is found by its entry name). The same entry name again replaces the earlier content, as tar does.
     */
    private static File uniqueTarget(final File target, final String entryName, final Map<File, String> entryOfFile) {
        File file = target;
        String owner;
        for (int i = 1; (owner = entryOfFile.putIfAbsent(file, entryName)) != null && !owner.equals(entryName); i++) {
            file = new File(target.getParentFile(), target.getName() + '_' + i);
        }
        return file;
    }

    /**
     * The path an entry is extracted to. Characters that are invalid on this file system (e.g. the ':' of a time
     * stamp on Windows) are replaced by '_'; names that would leave {@code base} are still rejected.
     */
    private static Path resolveEntry(final Path base, final String entryName) throws IOException {
        String name = entryName;
        final boolean hasDrive = name.length() > 1 && name.charAt(1) == ':';   // rejected by resolveWithin
        if (!hasDrive) {
            try {
                base.getFileSystem().getPath(name);
            } catch (InvalidPathException e) {
                // only what is invalid, so that a folder has the same name for all its entries; the separators stay:
                // an absolute name stays absolute and is rejected
                name = INVALID_CHARACTERS.matcher(name).replaceAll("_");
            }
        }
        return PathUtils.resolveWithin(base, name);
    }

    private static void copy(final InputStream in, final Path target, final byte[] data, final ExtractionLimits limits)
            throws IOException {
        try (OutputStream out = Files.newOutputStream(target)) {
            int count;
            while ((count = in.read(data)) != -1) {
                limits.addBytes(count);
                out.write(data, 0, count);
            }
        }
    }

    /**
     * Entry names use '/', may carry a leading "./" and a trailing '/' for directories.
     */
    static String normalizeEntryName(final String name) {
        if (name == null) {
            return "";
        }
        String n = name.replace('\\', '/');
        while (n.startsWith("./")) {
            n = n.substring(2);
        }
        while (n.endsWith("/")) {
            n = n.substring(0, n.length() - 1);
        }
        return n;
    }

    private Map<String, Boolean> getEntryIndex() throws IOException {
        synchronized (state) {
            if (state.closed) {
                throw new IOException("Virtual directory " + archiveFile + " has been closed");
            }
            if (entryIndex == null) {
                final Map<String, Boolean> index = new LinkedHashMap<>();
                // the index is built while a file is merely probed (open dialog, reader plug-ins): bound it like an
                // extraction, so millions of empty entries can't exhaust the heap
                final ExtractionLimits limits = ExtractionLimits.fromSystemProperties();
                try (ArchiveReader reader = openArchive()) {
                    if (reader.singleFileName != null) {
                        index.put(reader.singleFileName, Boolean.FALSE);
                    } else {
                        TarArchiveEntry entry;
                        while ((entry = reader.tar.getNextEntry()) != null) {
                            final String name = normalizeEntryName(entry.getName());
                            limits.addEntry(name);
                            if (!name.isEmpty() && !entry.isSymbolicLink()) {
                                index.put(name, entry.isDirectory());
                            }
                        }
                    }
                }
                entryIndex = Collections.unmodifiableMap(index);
            }
            return entryIndex;
        }
    }

    /**
     * Opens the archive: decompresses (gzip, bzip2, ... auto-detected) if needed, then reads it as tar. A
     * compressed file that does not hold a tar archive is presented as one file named after the archive without its
     * compression extension.
     */
    private ArchiveReader openArchive() throws IOException {
        final InputStream file = new BufferedInputStream(Files.newInputStream(archiveFile));
        try {
            String format = null;
            try {
                format = CompressorStreamFactory.detect(file);   // only peeks (mark/reset)
            } catch (CompressorException | IllegalArgumentException notCompressed) {
                // plain tar
            }
            InputStream raw = file;
            if (format != null) {
                try {
                    raw = new BufferedInputStream(new CompressorStreamFactory().createCompressorInputStream(format, file));
                } catch (CompressorException e) {
                    // a damaged header or a format without its library (xz): not a plain tar to be read from a
                    // half-consumed stream
                    throw new IOException("Unable to decompress the " + format + " archive " + archiveFile + ": "
                            + e.getMessage(), e);
                }
            }
            raw.mark(TAR_HEADER_SIZE);
            final byte[] header = new byte[TAR_HEADER_SIZE];
            int n = 0;
            int r;
            while (n < header.length && (r = raw.read(header, n, header.length - n)) > 0) {
                n += r;
            }
            raw.reset();
            final String archiveName = archiveFile.getFileName().toString();
            if (format != null && !isTgz(archiveName) && !isTbz(archiveName) && !isTarHeader(header, n)) {
                return new ArchiveReader(raw, singleFileName(archiveName));
            }
            return new ArchiveReader(raw, null);
        } catch (IOException | RuntimeException e) {
            file.close();   // the archive must not stay open (and locked on Windows)
            throw e;
        }
    }

    /** also recognises the old V7 format, which has no "ustar" magic but the same header checksum */
    private static boolean isTarHeader(final byte[] header, final int length) {
        if (TarArchiveInputStream.matches(header, length)) {
            return true;
        }
        try {
            return length == TAR_HEADER_SIZE && TarUtils.verifyCheckSum(header);
        } catch (IllegalArgumentException e) {
            return false;   // no number in the checksum field: ordinary data
        }
    }

    private static String singleFileName(final String archiveName) {
        final int dot = archiveName.lastIndexOf('.');
        return dot > 0 ? archiveName.substring(0, dot) : archiveName + ".data";
    }

    private static final class ArchiveReader implements AutoCloseable {
        final InputStream stream;
        final TarArchiveInputStream tar;
        final String singleFileName;

        ArchiveReader(final InputStream stream, final String singleFileName) {
            this.stream = stream;
            this.singleFileName = singleFileName;
            this.tar = singleFileName == null ? new TarArchiveInputStream(stream) : null;
        }

        @Override
        public void close() throws IOException {
            if (tar != null) {
                tar.close();
            } else {
                stream.close();
            }
        }
    }

    private File ensureDirectory(File targetDir, File extractDir) throws IOException {
        if (!targetDir.isDirectory()) {
            if (!targetDir.mkdirs()) {
                // if this fails, we try to correct eventually present invalid characters in the path or
                // shorten the path if it is too long for windows.
                final File ensuredTargetDir = ensureCorrectPathSegments(targetDir, extractDir);
                if (!ensuredTargetDir.isDirectory()) {
                    if (!ensuredTargetDir.mkdirs()) {
                        throw new IOException("unable to create directory: " + ensuredTargetDir.getAbsolutePath());
                    }
                }
                return ensuredTargetDir;
            }
        }

        return targetDir;
    }

    static File ensureCorrectPathSegments(File targetDir, File extractDir) {
        final String extractDirName = FileUtils.getFilenameWithoutExtension(extractDir);
        final StringTokenizer stringTokenizer = new StringTokenizer(targetDir.getAbsolutePath(), File.separator);

        final ArrayList<String> segmentList = new ArrayList<>();
        int pathLength = 0;
        while (stringTokenizer.hasMoreTokens()) {
            final String token = stringTokenizer.nextToken();
            segmentList.add(token);

            pathLength += token.length() + 1;
        }

        // overall target path is too long for windows, replace with a unique, shorter path
        if (pathLength > 255) {
            final long nanoTime = System.nanoTime();
            Path path = Paths.get(extractDir.getAbsolutePath());
            path = path.resolve(Long.toString(nanoTime));
            return path.toFile();
        }

        final String[] segments = segmentList.toArray(new String[0]);
        final int index = ArrayUtils.indexOf(segments, extractDirName) + 1;
        Path path = Paths.get(extractDir.getAbsolutePath());
        for (int i = index; i < segments.length; i++) {
            segments[i] = StringUtils.createValidName(segments[i], new char[]{'.', '-', '/'}, '_');
            path = path.resolve(segments[i]);
        }

        return path.toFile();
    }

    /**
     * Lists the entries (files and directories) whose relative path matches any of the patterns (all entries if no
     * pattern is given). Directory names carry no trailing '/'. An unreadable archive is logged and listed as empty.
     */
    @Override
    public String[] listAll(Pattern... patterns) {
        try {
            final List<String> names = new ArrayList<>();
            for (String name : getEntryIndex().keySet()) {
                if (matchFilters(name, patterns)) {
                    names.add(name);
                }
            }
            return names.toArray(new String[0]);
        } catch (IOException e) {
            SystemUtils.LOG.log(Level.SEVERE, "Unable to list " + archiveFile + ": " + e.getMessage(), e);
            return new String[0];
        }
    }


    private static final class VirtualDirTgzState implements CleanUpState {
        private File extractDir;
        private boolean ownsExtractDir;
        private boolean unpacked;
        private boolean closed;
        private Map<String, File> locationMap = new HashMap<>();

        @Override
        public synchronized void run() {
            closed = true;
            if (extractDir != null && ownsExtractDir) {
                FileUtils.deleteTree(extractDir);
            }
            extractDir = null;
            ownsExtractDir = false;
            unpacked = false;
            locationMap = new HashMap<>();
        }
    }
}
