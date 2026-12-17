package org.esa.snap.engine_utilities.dataio;

import com.bc.ceres.util.ArchivePathValidator;
import com.bc.ceres.core.VirtualDir;
import com.bc.ceres.util.CleanUpState;
import com.bc.ceres.util.CleanerRegistry;
import org.apache.commons.lang3.ArrayUtils;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.engine_utilities.commons.FilePath;
import org.esa.snap.engine_utilities.commons.FilePathInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorInputStream;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.esa.snap.core.util.io.FileUtils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Implementation of a virtual directory representing the contents of a tar or a tar-gz file.
 */
public class VirtualDirTgz extends VirtualDirEx {

    private static final int TRANSFER_BUFFER_SIZE = 1024 * 1024;

    private final Path archiveFile;
    private final VirtualDirTgzState state;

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
        final String lowerCaseFilename = filename.toLowerCase();
        return lowerCaseFilename.endsWith(".tgz") || lowerCaseFilename.endsWith(".tar.gz");
    }

    public static boolean isTbz(String filename) {
        final String lcName = filename.toLowerCase();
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
        File file = new File(state.extractDir, childRelativePath);
        if (!(file.isFile() || file.isDirectory())) {
            final File fileFromMapping = state.locationMap.get(childRelativePath);
            if (fileFromMapping == null) {
                throw new FileNotFoundException("The path '" + childRelativePath + "' does not exist in the folder '" + state.extractDir.getAbsolutePath() + "'.");
            }
            return fileFromMapping;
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
        try (TarArchiveInputStream tarStream = buildTarInputStream()) {

            TarArchiveEntry entry;
            List<String> entryNames = new ArrayList<>();
            while ((entry = tarStream.getNextTarEntry()) != null) {
                if (!entry.isDirectory()) {
                    entryNames.add(entry.getName());
                }
            }
            return entryNames.toArray(new String[0]);
        }
    }

    public boolean exists(String s) {
        return Files.exists(archiveFile);
    }

    @Override
    public void close() {
        CleanerRegistry.getInstance().cleanup(this);
    }

    @Override
    public boolean isCompressed() {
        final String fileName = archiveFile.getFileName().toString();
        return isTgz(fileName) || isTbz(fileName);
    }

    @Override
    public boolean isArchive() {
        return true;
    }


    @Override
    public File getTempDir() {
        return state.extractDir;
    }

    @Override
    public Path makeLocalTempFolder() throws IOException {
        if (state.extractDir == null) {
            state.extractDir = VirtualDir.createUniqueTempDir();
        }
        return state.extractDir.toPath();
    }

    public void ensureUnpacked(File unpackFolder) throws IOException {
        if (state.extractDir == null) {
            state.extractDir = (unpackFolder == null) ? VirtualDir.createUniqueTempDir() : unpackFolder;

            state.locationMap = new HashMap<>();
            try (TarArchiveInputStream tarStream = buildTarInputStream()) {
                byte[] data = new byte[TRANSFER_BUFFER_SIZE];
                TarArchiveEntry entry;
                String longLink = null;
                while ((entry = tarStream.getNextTarEntry()) != null) {
                    String entryName = entry.getName();
                    boolean entryIsLink = entry.isLink() || entry.isSymbolicLink();
                    if (longLink != null && longLink.startsWith(entryName)) {
                        entryName = longLink;
                        longLink = null;
                    }
                    ArchivePathValidator.checkName(entryName);
                    if (entry.isDirectory()) {
                        File directory = new File(state.extractDir, entryName);
                        ensureDirectory(directory, state.extractDir);

                        continue;
                    }

                    final String fileNameFromPath = FileUtils.getFilenameFromPath(entryName);
                    final int pathIndex = entryName.indexOf(fileNameFromPath);
                    String tarPath = null;
                    if (pathIndex > 0) {
                        tarPath = entryName.substring(0, pathIndex - 1);
                    }

                    File targetDir;
                    if (tarPath == null) {
                        targetDir = state.extractDir;
                    } else {
                        targetDir = new File(state.extractDir, tarPath);
                    }

                    final File ensuredDirectory = ensureDirectory(targetDir, state.extractDir);
                    final File targetFile = ArchivePathValidator.resolveChild(ensuredDirectory.toPath(), fileNameFromPath).toFile();
                    if (!entryIsLink && targetFile.isFile()) {
                        continue;
                    }

                    if (!entryIsLink && !targetFile.createNewFile()) {
                        throw new IOException("Unable to create file: " + targetFile.getAbsolutePath());
                    }

                    state.locationMap.put(entryName, targetFile);

                    try (FileOutputStream fileOutputStream = new FileOutputStream(targetFile);
                         BufferedOutputStream bufferedOutputStream = new BufferedOutputStream(fileOutputStream)) {

                        int count;
                        while ((count = tarStream.read(data)) != -1) {
                            bufferedOutputStream.write(data, 0, count);
                            //if the entry is a link, must be saved, since the name of the next entry depends on this
                            if (entryIsLink) {
                                longLink = (longLink == null ? "" : longLink) + new String(data, 0, count, StandardCharsets.UTF_8);
                            } else {
                                longLink = null;
                            }
                        }
                        // the last character is \u0000, so it must be removed
                        if (longLink != null) {
                            longLink = longLink.substring(0, longLink.length() - 1);
                        }
                        bufferedOutputStream.flush();
                    }
                }
            }
        }
    }

    private TarArchiveInputStream buildTarInputStream() throws IOException {
        final CompressorStreamFactory compressorStreamFactory = new CompressorStreamFactory();
        InputStream stream = null;

        try {
            stream = new BufferedInputStream(Files.newInputStream(archiveFile));
            final CompressorInputStream compressorInputStream = compressorStreamFactory.createCompressorInputStream(stream);
            return new TarArchiveInputStream(compressorInputStream);
        } catch (IOException | CompressorException | IllegalArgumentException ex) {
            if (stream == null) {
                throw new IOException("Cannot open file");
            }
            // maybe it's just a simple tar
            return new TarArchiveInputStream(stream);
        }
    }

    private File ensureDirectory(File targetDir, File extractDir) throws IOException {
        Path root = extractDir.toPath().toAbsolutePath();
        try {
            ArchivePathValidator.resolve(root, root.relativize(targetDir.toPath().toAbsolutePath()).toString());
            if (targetDir.isDirectory() || targetDir.mkdirs()) {
                return targetDir;
            }
        } catch (InvalidPathException e) {
            // Use the existing Windows name correction below.
        }
        final File ensuredTargetDir = ensureCorrectPathSegments(targetDir, extractDir);
        ArchivePathValidator.resolve(root, root.relativize(ensuredTargetDir.toPath()).toString());
        if (!ensuredTargetDir.isDirectory() && !ensuredTargetDir.mkdirs()) {
            throw new IOException("unable to create directory: " + ensuredTargetDir.getAbsolutePath());
        }
        return ensuredTargetDir;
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

    @Override
    public String[] listAll(Pattern... patterns) {
        List<String> fileNames;
        try (TarArchiveInputStream tis = buildTarInputStream()) {

            fileNames = new ArrayList<>();
            byte[] data = new byte[TRANSFER_BUFFER_SIZE];
            TarArchiveEntry entry;
            String longLink = null;
            while ((entry = tis.getNextTarEntry()) != null) {
                String entryName = entry.getName();
                boolean entryIsLink = entry.isLink() || entry.isSymbolicLink();
                if (longLink != null && longLink.startsWith(entryName)) {
                    entryName = longLink;
                    longLink = null;
                }
                // if the entry is a link, must be saved, since the name of the next entry depends on this
                if (entryIsLink) {
                    int count;
                    while ((count = tis.read(data)) != -1) {
                        longLink = (longLink == null ? "" : longLink) + new String(data, 0, count, StandardCharsets.UTF_8);
                    }
                } else {
                    longLink = null;
                    fileNames.add(entryName);
                }
                // the last character is \u0000, so it must be removed
                if (longLink != null) {
                    longLink = longLink.substring(0, longLink.length() - 1);
                }
            }
        } catch (IOException e) {
            // cannot open/read tar, list will be empty
            fileNames = new ArrayList<>();
        }
        return fileNames.toArray(new String[0]);
    }


    private static final class VirtualDirTgzState implements CleanUpState {
        private File extractDir;
        private HashMap<String, File> locationMap;

        @Override
        public synchronized void run() {
            if (extractDir != null) {
                FileUtils.deleteTree(extractDir);
                extractDir = null;
            }
            if (locationMap != null) {
                locationMap.clear();
                locationMap = null;
            }
        }
    }
}
