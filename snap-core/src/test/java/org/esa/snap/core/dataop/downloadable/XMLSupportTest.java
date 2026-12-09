package org.esa.snap.core.dataop.downloadable;

import org.jdom2.Document;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class XMLSupportTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static Document load(final String xml) throws IOException {
        return XMLSupport.LoadXML(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void testExternalGeneralEntityIsNotResolved() throws Exception {
        final File secret = tmp.newFile("secret.txt");
        Files.write(secret.toPath(), "TOP-SECRET".getBytes(StandardCharsets.UTF_8));
        final String xml = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE r [ <!ENTITY xxe SYSTEM \"" + secret.toURI() + "\"> ]>\n"
                + "<r>&xxe;</r>";
        try {
            final Document doc = load(xml);
            assertFalse("external entity must not be expanded", doc.getRootElement().getValue().contains("TOP-SECRET"));
        } catch (IOException e) {
            // refusing the document is also acceptable
        }
    }

    @Test
    public void testExternalParameterEntityIsNotResolved() throws Exception {
        final File dtd = tmp.newFile("evil.dtd");
        Files.write(dtd.toPath(), "<!ENTITY injected \"FROM-EXTERNAL-DTD\">".getBytes(StandardCharsets.UTF_8));
        final String xml = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE r [ <!ENTITY % ext SYSTEM \"" + dtd.toURI() + "\"> %ext; ]>\n"
                + "<r>&injected;</r>";
        try {
            final Document doc = load(xml);
            assertFalse(doc.getRootElement().getValue().contains("FROM-EXTERNAL-DTD"));
        } catch (IOException e) {
            // refusing the document is also acceptable
        }
    }

    @Test
    public void testExternalDtdIsNotFetched() throws Exception {
        // a DOCTYPE pointing at a DTD that does not exist must not fail the load (it is never fetched)
        final String xml = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE product SYSTEM \"file:///does/not/exist/product.dtd\">\n"
                + "<product><name>S1</name></product>";
        final Document doc = load(xml);
        assertEquals("S1", doc.getRootElement().getChildText("name"));
    }

    @Test
    public void testInternalEntitiesStillWork() throws Exception {
        final String xml = "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE r [ <!ENTITY mission \"SENTINEL-1\"> ]>\n"
                + "<r><m>&mission;</m><a>&amp;&lt;</a></r>";
        final Document doc = load(xml);
        assertEquals("SENTINEL-1", doc.getRootElement().getChildText("m"));
        assertEquals("&<", doc.getRootElement().getChildText("a"));
    }

    @Test
    public void testLoadFromPath() throws Exception {
        final File f = new File(tmp.getRoot(), "with space.xml");
        Files.write(f.toPath(), "<r><x>1</x></r>".getBytes(StandardCharsets.UTF_8));
        assertEquals("1", XMLSupport.LoadXML(f.getAbsolutePath()).getRootElement().getChildText("x"));
    }
}
