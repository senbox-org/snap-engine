package org.esa.snap.engine_utilities.dataio;

import com.bc.ceres.util.CleanUpState;
import com.bc.ceres.util.CleanerRegistry;
import org.esa.snap.engine_utilities.commons.AbstractVirtualPath;
import org.esa.snap.engine_utilities.commons.FilePath;
import org.esa.snap.engine_utilities.commons.FilePathInputStream;
import org.esa.snap.engine_utilities.commons.VirtualDirPath;
import org.esa.snap.core.util.io.FileUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Objects;
import java.util.regex.Pattern;

import static org.esa.snap.core.util.CollectionHelper.firstOrDefault;

/**
 * Private implementation of a wrapper over the "classic" VirtualDir class.
 * It is needed because the implementations of VirtualDir are not visible, and hence their
 * methods cannot be overridden.
 * With the exception of the getFile() method, all the methods are delegated to the wrapped instance.
 *
 * Another difference from the File/Dir/Zip implementations of VirtualDir is the ability to get files
 * on partial matches of the names (see findKeyFile() method)
 *
 * @author Cosmin Cara
 */
class VirtualDirWrapper extends VirtualDirEx {

    private final AbstractVirtualPath wrapped;
    private final Map<String, String> files;
    private final VirtualDirWrapperState state;

    public VirtualDirWrapper(AbstractVirtualPath dir) {
        Objects.requireNonNull(dir, "dir");
        this.wrapped = dir;
        this.files = new ConcurrentHashMap<>();
        this.state = new VirtualDirWrapperState(dir);
        CleanerRegistry.getInstance().register(this, state);
    }

    @Override
    public Path buildPath(String first, String... more) {
        return this.wrapped.buildPath(first, more);
    }

    @Override
    public String getFileSystemSeparator() {
        return this.wrapped.getFileSystemSeparator();
    }

    @Override
    public String getBasePath() {
        return this.wrapped.getBasePath();
    }

    @Override
    public File getBaseFile() {
        return this.wrapped.getBaseFile();
    }

    @Override
    public FilePath getFilePath(String childRelativePath) throws IOException {
        return this.wrapped.getFilePath(childRelativePath);
    }

    @Override
    public FilePathInputStream getInputStream(String relativePath) throws IOException {
        FilePathInputStream inputStream;
        try {
            inputStream = this.wrapped.getInputStream(relativePath);
        } catch (FileNotFoundException e) {
            inputStream = this.wrapped.getInputStreamIgnoreCaseIfExists(relativePath);
            if (inputStream == null) {
                inputStream = getInputStreamIgnoreCaseFromTempDirIfExists(relativePath);
            }
        }
        if (inputStream == null) {
            String key = FileUtils.getFilenameFromPath(relativePath).toLowerCase(java.util.Locale.ROOT);
            String path = findKeyFile(key);
            if (path == null) {
                throw new FileNotFoundException(String.format("File %s does not exist", relativePath));
            } else {
                try {
                    // the "classic" way
                    inputStream = getInputStreamInner(path);
                } catch (IOException e) {
                    if (isArchive()) {
                        inputStream = getInputStreamInner(path);
                    } else {
                        inputStream = getInputStreamIgnoreCaseFromTempDirIfExists(path);
                    }
                }
            }
        }
        return inputStream;
    }

    @Override
    public File getFile(String relativePath) throws IOException {
        File file;
        try {
            file = this.wrapped.getFile(relativePath);
        } catch (FileNotFoundException e) {
            Path path = this.wrapped.getFileIgnoreCaseIfExists(relativePath);
            if (path == null) {
                file = getFileIgnoreCaseFromTempDirIfExists(relativePath);
            } else {
                file = path.toFile();
            }
        }
        if (file == null || !Files.exists(file.toPath())) {
            //If no identical name found, look for a name in uppercase (needed for some Deimos products on Linux)
            file = upperCaseNameInTempDir(relativePath);
            if(file == null || !Files.exists(file.toPath())) {
                String key = FileUtils.getFilenameFromPath(relativePath).toLowerCase(java.util.Locale.ROOT);
                String path = findKeyFile(key);
                if (path == null) {
                    throw new FileNotFoundException(String.format("File %s does not exist", relativePath));
                } else {
                    try {
                        // the "classic" way
                        file = getFileInner(path);
                    } catch (FileNotFoundException e) {
                        if (isArchive()) {
                            file = getFileInner(path);
                        } else {
                            file = getFileIgnoreCaseFromTempDirIfExists(path);
                        }
                    }
                }
            }
        }
        return file;
    }

    /**
     * The name with its part before the last '_' (or before the extension) upper-cased, inside the temp folder;
     * null when there is no temp folder or the name has no extension.
     */
    private File upperCaseNameInTempDir(final String relativePath) throws IOException {
        final File tempDir = wrapped.getTempDir();
        final int dot = relativePath.lastIndexOf('.');
        if (tempDir == null || dot < 0) {
            return null;
        }
        final String extension = relativePath.substring(dot);
        final int underscore = relativePath.lastIndexOf('_');
        if (underscore >= 0 && underscore < dot) {
            final String fileName = relativePath.substring(0, underscore).toUpperCase(java.util.Locale.ROOT);
            final String fileSuffix = relativePath.substring(underscore, dot);
            return new File(tempDir, fileName + fileSuffix + extension);
        }
        return new File(tempDir, relativePath.substring(0, dot).toUpperCase(java.util.Locale.ROOT) + extension);
    }

    private File getFileIgnoreCaseFromTempDirIfExists(String childRelativePath) throws IOException {
        File tempDir = this.wrapped.getTempDir();
        if (tempDir != null) {
            Path file = VirtualDirPath.findFileIgnoreCase(tempDir.toPath(), childRelativePath);
            if (file != null) {
                return file.toFile();
            }
        }
        return null;
    }

    private FilePathInputStream getInputStreamIgnoreCaseFromTempDirIfExists(String childRelativePath) throws IOException {
        File file = getFileIgnoreCaseFromTempDirIfExists(childRelativePath);
        if (file != null) {
            Path filePath = file.toPath();
            InputStream inputStream = Files.newInputStream(filePath);
            return new FilePathInputStream(filePath, inputStream, null);
        }
        return null;
    }

    private File getFileInner(String path) throws IOException {
        // folders use the platform separator (the code used to force '\\', so nested paths failed on Linux/macOS)
        final String pathSeparator;
        if (!this.wrapped.isArchive() && !this.wrapped.getBasePath().toLowerCase(java.util.Locale.ROOT).endsWith("tar")) {
            pathSeparator = File.separator;
            path = path.replace('/', File.separatorChar);
        } else {
            pathSeparator = "/";
        }
        try {
            //if the path letter case is correct, there is no need to read all the path tree
            File result = this.wrapped.getFile(path);
            if (result != null) {
                return result;
            }
        } catch (FileNotFoundException ignored) {
            // do nothing
        }
        String newRelativePath = computeNewRelativePath(path, pathSeparator);
        return this.wrapped.getFile(newRelativePath);
    }

    private String computeNewRelativePath(String path, String pathSeparator) throws IOException {
        String[] relativePathArray = path.split(Pattern.quote(pathSeparator));
        String newRelativePath = "";
        String[] files = this.wrapped.list("");
        int index = 0;
        while (files != null && files.length > 0 && index < relativePathArray.length) {
            boolean found = false;
            for (String file : files) {
                if (relativePathArray[index].equalsIgnoreCase(file)) {
                    newRelativePath += file + pathSeparator;
                    index++;
                    found = true;
                    if (index < relativePathArray.length) {//there are still subfolders/subfiles to be searched
                        files = this.wrapped.list(newRelativePath);
                    }
                    break;
                }
            }
            if (!found) {//if no subfolder/subfile did not matched the search, it makes no sense to continue searching
                break;
            }
        }
        if (index > 0) {//if the file was found (meaning the index is not 0), then the last path separator should be removed!
            newRelativePath = newRelativePath.substring(0, newRelativePath.length() - pathSeparator.length());
        }
        if (index == 0) {
            throw new FileNotFoundException("No case-insensitive match for '" + path + "' in " + getBasePath());
        }
        return newRelativePath;
    }

    private FilePathInputStream getInputStreamInner(String path) throws IOException {
        // folders use the platform separator (the code used to force '\\', so nested paths failed on Linux/macOS)
        final String pathSeparator;
        if (!this.wrapped.isArchive() && !this.wrapped.getBasePath().toLowerCase(java.util.Locale.ROOT).endsWith("tar")) {
            pathSeparator = File.separator;
            path = path.replace('/', File.separatorChar);
        } else {
            pathSeparator = "/";
        }
        try {
            //if the path letter case is correct, there is no need to read all the path tree
            FilePathInputStream result = this.wrapped.getInputStream(path);
            if (result != null) {
                return result;
            }
        } catch (FileNotFoundException ignored) {
            // do nothing
        }
        String newRelativePath = computeNewRelativePath(path, pathSeparator);
        return this.wrapped.getInputStream(newRelativePath);
    }

    @Override
    public String[] list(String s) throws IOException {
        return this.wrapped.list(s);
    }

    @Override
    public boolean exists(String s) {
        return this.wrapped.exists(s);
    }

    @Override
    public void close() {
        CleanerRegistry.getInstance().cleanup(this);
    }

    @Override
    public boolean isCompressed() {
        return this.wrapped.isCompressed();
    }

    @Override
    public boolean isArchive() {
        return this.wrapped.isArchive();
    }

    @Override
    public File getTempDir() throws IOException {
        return this.wrapped.getTempDir();
    }

    @Override
    public Path makeLocalTempFolder() throws IOException {
        return this.wrapped.makeLocalTempFolder();
    }


    @Override
    public String[] listAll(Pattern...patterns) {
        String[] list = super.listAll(patterns);
        Arrays.stream(list).forEach(item -> this.files.put(FileUtils.getFilenameFromPath(item).toLowerCase(java.util.Locale.ROOT), item));
        return list;
    }

    @Override
    public String[] listAllFilesWithPath() {
        String[] list = super.listAll();
        if(!this.files.isEmpty()) {
            this.files.clear();
        }
        Arrays.stream(list).forEach(item -> files.put(item.toLowerCase(java.util.Locale.ROOT), item));
        return list;
    }

    private String findKeyFile(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        if (this.files.isEmpty()) {
            listAll(); // the name index is filled by listAll
        }
        String ret = this.files.get(key);
        if (ret == null) {
            String namePart = FileUtils.getFilenameWithoutExtension(FileUtils.getFilenameFromPath(key));
            String extPart = FileUtils.getExtension(key);
            ret = firstOrDefault(this.files.keySet(),
                    k -> {
                        String name = FileUtils.getFilenameWithoutExtension(FileUtils.getFilenameFromPath(k));
                        name = name.substring(name.lastIndexOf("/") + 1);
                        return (extPart != null && extPart.equalsIgnoreCase(FileUtils.getExtension(k))) && namePart.equals(name);
                    });
            //If no identical name found, look for a name that could be a truncated name of key (needed for some Deimos products)
            if(ret == null) {
                ret = firstOrDefault(this.files.keySet(),
                        k -> {
                            String name = FileUtils.getFilenameWithoutExtension(FileUtils.getFilenameFromPath(k));
                            name = name.substring(name.lastIndexOf("/") + 1);
                            return (extPart != null && extPart.equalsIgnoreCase(FileUtils.getExtension(k))) && namePart.startsWith(name);
                        });
            }
        }
        return ret;
    }


    private static final class VirtualDirWrapperState implements CleanUpState {
        private AbstractVirtualPath wrapped;

        private VirtualDirWrapperState(AbstractVirtualPath wrapped) {
            this.wrapped = wrapped;
        }

        @Override
        public synchronized void run() {
            if (wrapped != null) {
                try {
                    wrapped.close();
                } finally {
                    wrapped = null;
                }
            }
        }
    }
}
