package org.esa.snap.engine_utilities.commons;

import com.bc.ceres.core.VirtualDir;
import com.bc.ceres.util.CleanUpState;
import com.bc.ceres.util.CleanerRegistry;
import eu.esa.snap.core.lib.FileHelper;
import eu.esa.snap.core.lib.NotRegularFileException;
import org.esa.snap.engine_utilities.file.AbstractFile;
import org.esa.snap.engine_utilities.util.ExtractionLimits;
import org.esa.snap.engine_utilities.util.PathUtils;

import java.io.*;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

/**
 * Created by jcoravu on 9/4/2019.
 */
public abstract class AbstractVirtualPath extends VirtualDir {

    private static final Logger logger = Logger.getLogger(AbstractVirtualPath.class.getName());

    private final boolean copyFilesOnLocalDisk;
    private final AbstractVirtualPathState state;

    protected AbstractVirtualPath(boolean copyFilesOnLocalDisk) {
        this.copyFilesOnLocalDisk = copyFilesOnLocalDisk;
        this.state = new AbstractVirtualPathState();
        CleanerRegistry.getInstance().register(this, state);
    }

    public abstract Path buildPath(String first, String... more);

    public abstract String getFileSystemSeparator();

    public abstract Path getFileIgnoreCaseIfExists(String relativePath) throws IOException;

    public abstract FilePathInputStream getInputStreamIgnoreCaseIfExists(String relativePath) throws IOException;

    public abstract FilePathInputStream getInputStream(String path) throws IOException;

    public abstract FilePath getFilePath(String childRelativePath) throws IOException;

    @Override
    public void close() {
        CleanerRegistry.getInstance().cleanup(this);
        copyLocks.clear();
    }

    /** @throws IOException after {@link #close()}: a copy would land in a temporary folder nobody deletes */
    private void ensureOpen() throws IOException {
        synchronized (state) {
            if (state.closed) {
                throw new IOException("Virtual directory " + getBasePath() + " has been closed");
            }
        }
    }


    @Override
    public File getTempDir() throws IOException {
        synchronized (state) {
            return state.localTempDir;
        }
    }

    public Path makeLocalTempFolder() throws IOException {
        synchronized (state) {
            if (state.closed) {
                throw new IOException("Virtual directory " + getBasePath() + " has been closed");
            }
            if (state.localTempDir == null) {
                state.localTempDir = VirtualDir.createUniqueTempDir();
            }
            return state.localTempDir.toPath();
        }
    }

    /** one lock per local target, so concurrent requests for the same entry don't truncate each other */
    private final ConcurrentHashMap<Path, Object> copyLocks = new ConcurrentHashMap<>();

    /**
     * Total size and number of the files this instance copies out of the archive (a deflate bomb, or a directory
     * copy of a huge archive, must not fill the disk). Guarded by itself.
     */
    private final ExtractionLimits copyLimits = ExtractionLimits.fromSystemProperties();

    /**
     * Returns the entry itself, or - when this instance copies files on the local disk - a local copy of it inside
     * the temporary folder. A directory entry is copied with its whole subtree. The local path is confined to the
     * temporary folder ({@code ..} and absolute names are rejected with an IOException).
     */
    protected final Path copyFileOnLocalDiskIfNeeded(Path entryPath, String childRelativePath) throws IOException {
        if (!this.copyFilesOnLocalDisk) {
            // do not copy the file from the zip archive on the local disk
            return entryPath;
        }
        childRelativePath = stripLeadingSeparators(childRelativePath);
        if (Files.isRegularFile(entryPath)) {
            final Path localFilePath = PathUtils.resolveWithin(makeLocalTempFolder(), childRelativePath);
            copyIfNeeded(entryPath, localFilePath);
            return localFilePath;
        }
        if (Files.isDirectory(entryPath)) {
            final Path localDir = PathUtils.resolveWithin(makeLocalTempFolder(), childRelativePath);
            Files.createDirectories(localDir);
            try (Stream<Path> tree = Files.walk(entryPath)) {
                for (Path p : (Iterable<Path>) tree::iterator) {
                    final String rel = entryPath.relativize(p).toString();
                    if (rel.isEmpty()) {
                        continue;
                    }
                    final Path local = PathUtils.resolveWithin(localDir, rel);
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(local);
                    } else if (Files.isRegularFile(p)) {
                        copyIfNeeded(p, local);
                    }
                }
            }
            return localDir;
        }
        return entryPath;
    }

    /** archive entry names are relative to the archive root even when written as "/a/b" */
    static String stripLeadingSeparators(final String name) {
        int i = 0;
        while (i < name.length() && (name.charAt(i) == '/' || name.charAt(i) == File.separatorChar)) {
            i++;
        }
        return name.substring(i);
    }

    private void copyIfNeeded(final Path entryPath, final Path localFilePath) throws IOException {
        final Object lock = copyLocks.computeIfAbsent(localFilePath, k -> new Object());
        synchronized (lock) {
            ensureOpen();
            if (FileHelper.canCopyOrReplaceFile(entryPath, localFilePath)) {
                synchronized (copyLimits) {
                    copyLimits.addEntry(entryPath.toString());
                }
                final Path parentFolder = localFilePath.getParent();
                if (logger.isLoggable(Level.FINE)) {
                    logger.log(Level.FINE, "Copy file '" + entryPath + "' to local folder '" + parentFolder + "'.");
                }
                Files.createDirectories(parentFolder);
                // copy next to the target and move it into place: readers never see a partial file
                final Path tmp = Files.createTempFile(parentFolder, "cpy", ".part");
                try {
                    try (InputStream in = Files.newInputStream(entryPath);
                         OutputStream out = Files.newOutputStream(tmp)) {
                        final byte[] buffer = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buffer)) > 0) {
                            synchronized (copyLimits) {
                                copyLimits.addBytes(n);   // counts what is really inflated, not the declared size
                            }
                            out.write(buffer, 0, n);
                        }
                    }
                    ensureOpen();   // closed meanwhile: don't recreate files in the deleted folder
                    Files.move(tmp, localFilePath, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
        }
    }

    /**
     * @throws IOException if the path is not on the default file system (e.g. an entry inside a zip that was not
     *                     copied to the local disk) and therefore cannot be returned as a {@link File}
     */
    protected static File toLocalFile(final Path path) throws IOException {
        try {
            return path.toFile();
        } catch (UnsupportedOperationException e) {
            throw new IOException("The path '" + path + "' is inside an archive and was not copied to the local disk;"
                                          + " use getInputStream or getFilePath instead.", e);
        }
    }


    protected static FilePathInputStream getBufferedInputStream(Path child, Closeable closeable) throws IOException {
        if (Files.isRegularFile(child)) {
            // the child is a file
            InputStream inputStream = Files.newInputStream(child);
            BufferedInputStream bufferedInputStream = new BufferedInputStream(inputStream, AbstractFile.BUFFER_SIZE);
            InputStream inputStreamToReturn;
            if (child.toString().endsWith(".gz")) {
                inputStreamToReturn = new GZIPInputStream(bufferedInputStream);
            } else {
                inputStreamToReturn = bufferedInputStream;
            }
            return new FilePathInputStream(child, inputStreamToReturn, closeable);
        } else {
            throw new NotRegularFileException(child.toString());
        }
    }

    protected static class FindChildItemVisitor extends SimpleFileVisitor<Path> {

        private final Path childPathToFind;

        private Path existingChildPath;

        public FindChildItemVisitor(Path childPathToFind) {
            this.childPathToFind = childPathToFind;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
            return checkItem(dir);
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
            return checkItem(file);
        }

        private FileVisitResult checkItem(Path currentPath) {
            if (currentPath.toString().equalsIgnoreCase(this.childPathToFind.toString())) {
                this.existingChildPath = currentPath;
                return FileVisitResult.TERMINATE;
            }
            return FileVisitResult.CONTINUE;
        }

        Path getExistingChildPath() {
            return this.existingChildPath;
        }
    }


    private static final class AbstractVirtualPathState implements CleanUpState {
        private File localTempDir;
        private boolean closed;

        @Override
        public synchronized void run() {
            closed = true;
            if (localTempDir != null) {
                deleteFileTree(localTempDir);
                localTempDir = null;
            }
        }
    }
}
