package com.bc.ceres.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Validates archive entry destinations to guard against path traversal
 * (CWE-22, SNAP-4408). These methods do not create files or directories.
 * <p>
 * Use {@link #resolveChild(Path, String)} before writing an entry that must
 * have its own destination. Use {@link #resolve(Path, String)} when a directory
 * entry may represent the extraction root itself.
 * <p>
 * Callers must supply a trusted extraction root and prevent untrusted changes
 * to the directory tree during extraction. Validation and the subsequent
 * filesystem operation are separate, so a path component can change between them.
 */
public final class ArchivePathValidator {
    private ArchivePathValidator() {
    }

    /**
     * Checks the entry name without accessing the filesystem. Both forward and
     * backward slashes count as separators. A {@code ..} component is rejected
     * even if normalizing the path would keep it inside the extraction root.
     * <p>
     * This check alone cannot establish whether the destination is safe to open.
     *
     * @param name the archive entry name
     * @throws IOException if the name starts with a separator or a Windows drive
     *                     prefix, or contains a parent-directory component
     * @see #resolve(Path, String)
     */
    public static void checkName(String name) throws IOException {
        // Check both separator styles regardless of the host filesystem.
        String portable = name.replace('\\', '/');
        if (portable.startsWith("/") || portable.matches("^[A-Za-z]:.*") ||
                ("/" + portable + "/").contains("/../")) {
            throw new IOException("[SNAP-4408] CWE-22 (Improper Limitation of a Pathname to a Restricted Directory)\nAttack attempt by path traversal, successfully mitigated!\nInvalid archive entry: " + name);
        }
    }

    /**
     * Resolves an entry against the extraction root after checking its name.
     * The normalized destination may equal the root, as for {@code ./}.
     * Each component below the root is checked for symbolic links, including
     * links pointing inside the root. Existing components must also resolve
     * within the real path of the root.
     *
     * @param root the trusted extraction directory
     * @param name the archive entry name
     * @return the result of {@code root.resolve(name)}, without further normalization
     * @throws IOException if the name is invalid, the destination escapes the root,
     *                     a symbolic link is encountered below the root, or real
     *                     path resolution fails
     * @see #checkName(String)
     * @see #resolveChild(Path, String)
     */
    public static Path resolve(Path root, String name) throws IOException {
        checkName(name);
        try {
            Path target = root.resolve(name);
            // Compare normalized absolute paths while preserving the caller's path form for the result.
            Path base = root.toAbsolutePath().normalize();
            Path absolute = target.toAbsolutePath().normalize();
            if (!absolute.startsWith(base)) {
                throw new IOException("[SNAP-4408] CWE-22 (Improper Limitation of a Pathname to a Restricted Directory)\nAttack attempt by path traversal, successfully mitigated!\nArchive entry outside destination: " + name);
            }
            // An existing parent can redirect extraction even when the final file does not exist yet.
            Path current = base;
            for (Path part : base.relativize(absolute)) {
                current = current.resolve(part);
                if (Files.isSymbolicLink(current) || (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
                        && !current.toRealPath().startsWith(base.toRealPath()))) {
                    throw new IOException("[SNAP-4408] CWE-22 (Improper Limitation of a Pathname to a Restricted Directory)\nAttack attempt by path traversal, successfully mitigated!\nUnsafe archive destination: " + name);
                }
            }
            return target;
        } catch (InvalidPathException e) {
            throw new IOException("[SNAP-4408] CWE-22 (Improper Limitation of a Pathname to a Restricted Directory)\nAttack attempt by path traversal, successfully mitigated! Invalid archive entry: " + name, e);
        }
    }

    /**
     * Applies the checks in {@link #resolve(Path, String)} and requires a
     * destination strictly below the extraction root. This prevents an empty
     * name or {@code .} from selecting the root itself as an output file.
     *
     * @param root the trusted extraction directory
     * @param name the archive entry name
     * @return the resolved child path, without further normalization
     * @throws IOException if resolution fails or the normalized child path
     *                     equals the normalized root
     */
    public static Path resolveChild(Path root, String name) throws IOException {
        Path child = resolve(root, name);
        if (child.normalize().equals(root.normalize())) {
            throw new IOException("Missing archive entry name: " + name);
        }
        return child;
    }
}
