package org.esa.snap.engine_utilities.dataio.readers;

import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class BaseProductReaderPlugInTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static class TestPlugIn extends BaseProductReaderPlugIn {
        TestPlugIn() {
            super(null);
        }

        @Override
        public Class[] getInputTypes() {
            return new Class[]{File.class, Path.class, String.class};
        }

        @Override
        public ProductReader createReaderInstance() {
            return null;
        }

        @Override
        public String[] getFormatNames() {
            return new String[]{"TEST"};
        }

        @Override
        public String[] getDefaultFileExtensions() {
            return new String[]{".xml", ".zip"};
        }

        @Override
        public String getDescription(Locale locale) {
            return "test";
        }

        @Override
        protected String[] getMinimalPatternList() {
            return new String[]{".*METADATA\\.XML", ".*IMG_.*\\.TIF"};
        }

        @Override
        protected String[] getExclusionPatternList() {
            return new String[0];
        }

        @Override
        protected void registerRGBProfile() {
        }
    }

    private Path zip(final String name, final String... entries) throws Exception {
        final Path zip = tmp.getRoot().toPath().resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String e : entries) {
                out.putNextEntry(new ZipEntry(e));
                out.write("x".getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zip;
    }

    @Test
    public void testArchiveQualificationAndReplacedArchive() throws Exception {
        final TestPlugIn plugIn = new TestPlugIn();
        final Path zip = zip("p.zip", "P/METADATA.XML", "P/IMG_01.TIF");
        assertEquals(DecodeQualification.INTENDED, plugIn.getDecodeQualification(zip.toFile()));

        // the same file name, replaced by an archive that is not this product: the cached listing must not be used
        Files.delete(zip);
        zip("p.zip", "P/other.txt");
        Files.setLastModifiedTime(zip, FileTime.fromMillis(System.currentTimeMillis() + 10_000));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(zip.toFile()));
    }

    @Test
    public void testNeverThrows() throws Exception {
        final TestPlugIn plugIn = new TestPlugIn();
        final Path notAZip = tmp.getRoot().toPath().resolve("broken.zip");
        Files.write(notAZip, new byte[]{1, 2, 3, 4});
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(notAZip.toFile()));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(new File(tmp.getRoot(), "missing.zip")));
        assertEquals(DecodeQualification.UNABLE, plugIn.getDecodeQualification(new Object()));
    }

    @Test
    public void testConcurrentQualification() throws Exception {
        final TestPlugIn plugIn = new TestPlugIn();
        final Path[] zips = new Path[8];
        for (int i = 0; i < zips.length; i++) {
            zips[i] = zip("p" + i + ".zip", "P/METADATA.XML", "P/IMG_01.TIF");
        }
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final Future<?>[] results = new Future<?>[64];
            for (int i = 0; i < results.length; i++) {
                final Path z = zips[i % zips.length];
                results[i] = pool.submit(() -> plugIn.getDecodeQualification(z.toFile()));
            }
            for (Future<?> f : results) {
                assertEquals(DecodeQualification.INTENDED, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void testEnforcerUnderTurkishLocale() {
        final Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"));
            final ProductContentEnforcer enforcer = ProductContentEnforcer.create(
                    new String[]{".*IMG_INFO\\.XML"}, new String[0]);
            // "I" lower-cased under tr is a dotless i, which the patterns do not match
            assertTrue(enforcer.isConsistent(Arrays.asList("PRODUCT/IMG_INFO.XML")));
            assertTrue(enforcer.isConsistent(new String[]{"product/img_info.xml"}));
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    public void testEnforcerRules() {
        final ProductContentEnforcer enforcer = ProductContentEnforcer.create(
                new String[]{".*a\\.xml", ".*b\\.tif"}, new String[]{".*bad.*"});
        assertTrue(enforcer.isConsistent(Arrays.asList("x/A.XML", "x/b.tif")));
        assertFalse(enforcer.isConsistent(Arrays.asList("x/A.XML")));
        assertFalse(enforcer.isConsistent(Arrays.asList("x/A.XML", "x/b.tif", "x/bad.txt")));
        assertFalse(enforcer.isConsistent((String[]) null));
        assertEquals(0, ProductContentEnforcer.create(null, null).getMinimalFilePatternList().length);
    }
}
