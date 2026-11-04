package io.github.androiddesktop;

import android.content.Context;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.github.androiddesktop.office.SelfOfficeDocument;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

/** Exercises the packaged Rust library through the real Android JNI boundary, off the UI thread. */
@RunWith(AndroidJUnit4.class)
public class SelfOfficeNativeTest {
    private File directory;

    @Before public void createDirectory() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        directory = new File(context.getCacheDir(), "self-office-jni-" + UUID.randomUUID());
        assertTrue(directory.mkdir());
    }

    @After public void deleteOwnFiles() {
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) assertTrue(file.delete());
        assertTrue(directory.delete());
    }

    @Test public void docxUnicodeAndStructureSurviveNativeSaveAndReopen() throws Exception {
        textRoundtrip("docx", "word/document.xml");
    }

    @Test public void odtUnicodeAndStructureSurviveNativeSaveAndReopen() throws Exception {
        textRoundtrip("odt", "content.xml");
    }

    @Test public void computedStylesSurviveJniEditSaveAndReopen() throws Exception {
        for (String format : new String[]{"docx", "odt"}) {
            File template = new File(directory, "template." + format);
            File source = new File(directory, "styled." + format);
            File saved = new File(directory, "saved." + format);
            try (NativeDocument blank = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
                blank.execute(new JSONObject().put("action", "save_to").put("path", template.getAbsolutePath()));
            }
            Map<String, String> parts = new LinkedHashMap<>();
            if ("docx".equals(format)) {
                String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
                parts.put("word/document.xml", "<w:document xmlns:w=\"" + ns + "\"><w:body><w:p><w:pPr><w:pStyle w:val=\"Body\"/><w:jc w:val=\"center\"/><w:keepNext w:val=\"0\"/></w:pPr><w:r><w:rPr><w:rStyle w:val=\"Emph\"/><w:b w:val=\"0\"/></w:rPr><w:t>Original</w:t></w:r></w:p></w:body></w:document>");
                parts.put("word/styles.xml", "<w:styles xmlns:w=\"" + ns + "\"><w:style w:type=\"paragraph\" w:styleId=\"Body\"><w:pPr><w:ind w:left=\"720\"/><w:spacing w:after=\"80\" w:line=\"360\"/><w:keepNext/></w:pPr><w:rPr><w:b/><w:sz w:val=\"24\"/></w:rPr></w:style><w:style w:type=\"character\" w:styleId=\"Emph\"><w:rPr><w:color w:val=\"FF3300\"/></w:rPr></w:style></w:styles>");
            } else {
                String namespaces = "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" xmlns:style=\"urn:oasis:names:tc:opendocument:xmlns:style:1.0\" xmlns:fo=\"urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0\"";
                parts.put("content.xml", "<office:document-content " + namespaces + "><office:automatic-styles><style:style style:name=\"Emph\" style:family=\"text\"><style:text-properties fo:font-weight=\"normal\" fo:color=\"#FF3300\" fo:background-color=\"transparent\"/></style:style></office:automatic-styles><office:body><office:text><text:p text:style-name=\"Body\"><text:span text:style-name=\"Emph\">Original</text:span></text:p></office:text></office:body></office:document-content>");
                parts.put("styles.xml", "<office:document-styles " + namespaces + "><office:styles><style:style style:name=\"Body\" style:family=\"paragraph\"><style:paragraph-properties fo:text-align=\"center\" fo:margin-left=\"36pt\" fo:margin-bottom=\"4pt\" fo:line-height=\"150%\" fo:keep-with-next=\"auto\"/><style:text-properties fo:font-weight=\"bold\" fo:font-size=\"12pt\" fo:background-color=\"#FFFF00\"/></style:style></office:styles></office:document-styles>");
            }
            replaceDocumentParts(template, source, parts);
            try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeOpen(source.getAbsolutePath()))) {
                assertComputedStyle(document);
                document.execute(new JSONObject().put("action", "replace_run_text")
                        .put("paragraph", 0).put("run", 0).put("text", "猫😀"));
                assertComputedStyle(document);
                document.execute(new JSONObject().put("action", "save_to").put("path", saved.getAbsolutePath()));
                JSONObject undone = document.execute(new JSONObject().put("action", "undo"));
                assertTrue(undone.getBoolean("dirty"));
                assertTrue(undone.getBoolean("canRedo"));
                assertEquals("Original", text(document.query(paragraphs(0, 1)), 0));
                assertComputedStyle(document);
                assertFalse(document.execute(new JSONObject().put("action", "redo")).getBoolean("dirty"));
                assertComputedStyle(document);
            }
            try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(saved.getAbsolutePath()))) {
                assertEquals("猫😀", text(reopened.query(paragraphs(0, 1)), 0));
                assertComputedStyle(reopened);
            }
        }
    }

    private static void assertComputedStyle(NativeDocument document) throws Exception {
        JSONObject paragraph = document.query(paragraphs(0, 1)).getJSONArray("paragraphs").getJSONObject(0);
        JSONObject paragraphStyle = paragraph.getJSONObject("computedStyle");
        assertEquals("center", paragraphStyle.getString("alignment"));
        assertEquals("Body", paragraphStyle.getString("styleName"));
        assertFalse(paragraphStyle.getBoolean("keepWithNext"));
        assertFalse(paragraphStyle.has("bidi"));
        assertEquals("points", paragraphStyle.getJSONObject("indentLeft").getString("kind"));
        assertEquals(36.0, paragraphStyle.getJSONObject("indentLeft").getDouble("value"), 0.0);
        assertEquals(4.0, paragraphStyle.getJSONObject("spaceAfter").getDouble("value"), 0.0);
        assertEquals("multiple", paragraphStyle.getJSONObject("lineSpacing").getString("kind"));
        assertEquals(1.5, paragraphStyle.getJSONObject("lineSpacing").getDouble("value"), 0.0);
        JSONObject style = paragraph.getJSONArray("runs").getJSONObject(0).getJSONObject("computedStyle");
        assertFalse(style.getBoolean("bold"));
        assertEquals(12.0, style.getDouble("fontSizePt"), 0.0);
        assertEquals(0xFF3300, style.getInt("colorRgb"));
        assertEquals("Emph", style.getString("styleName"));
        assertFalse(style.has("italic"));
        assertFalse(style.has("highlightRgb"));
    }

    @Test public void undoRedoPreservesStructureSavepointsAndWorkbookValues() throws Exception {
        for (String format : new String[]{"docx", "odt"}) {
            File saved = new File(directory, "history." + format);
            try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
                assertFalse(document.query(info()).getBoolean("canUndo"));
                document.execute(new JSONObject().put("action", "replace_run_text").put("paragraph", 0).put("run", 0).put("text", "A😀\tB"));
                document.execute(new JSONObject().put("action", "save_to").put("path", saved.getAbsolutePath()));
                document.execute(new JSONObject().put("action", "append_paragraph").put("text", "second"));
                document.execute(new JSONObject().put("action", "remove_paragraph").put("paragraph", 0));
                document.execute(new JSONObject().put("action", "undo"));
                assertEquals(2, document.query(paragraphs(0, 4)).getInt("total"));
                assertFalse(document.execute(new JSONObject().put("action", "undo")).getBoolean("dirty"));
                assertTrue(document.execute(new JSONObject().put("action", "undo")).getBoolean("dirty"));
                assertEquals("", text(document.query(paragraphs(0, 1)), 0));
                JSONObject redone = document.execute(new JSONObject().put("action", "redo"));
                assertFalse(redone.getBoolean("dirty"));
                long revision = redone.getLong("revision");
                assertThrows(IllegalArgumentException.class, () -> document.execute(new JSONObject()
                        .put("action", "replace_text_range").put("paragraph", 0).put("start_utf16", 2).put("end_utf16", 2).put("text", "bad")));
                assertTrue(document.query(info()).getBoolean("canRedo"));
                assertEquals(revision, document.query(info()).getLong("revision"));
                document.execute(new JSONObject().put("action", "replace_text_range").put("paragraph", 0)
                        .put("start_utf16", 0).put("end_utf16", 1).put("text", "X"));
                assertFalse(document.query(info()).getBoolean("canRedo"));
                document.execute(new JSONObject().put("action", "save"));
            }
            try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(saved.getAbsolutePath()))) {
                assertEquals("X😀\tB", reopened.query(new JSONObject().put("query", "paragraph_text").put("paragraph", 0)).getString("text"));
                assertFalse(reopened.query(info()).getBoolean("canUndo"));
            }
        }
        File saved = new File(directory, "history.xlsx");
        try (NativeDocument book = new NativeDocument(DesktopCoreNative.selfOfficeCreateWorkbook(saved.getAbsolutePath(), "Sheet1"))) {
            setCell(book, "A1", "text", "猫");
            book.execute(new JSONObject().put("action", "save"));
            setCell(book, "A1", "number", 9);
            book.execute(new JSONObject().put("action", "save"));
            assertTrue(book.execute(new JSONObject().put("action", "undo")).getBoolean("dirty"));
            book.execute(new JSONObject().put("action", "save"));
        }
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(saved.getAbsolutePath()))) {
            JSONObject value = reopened.query(cells("A1", "A1")).getJSONArray("cells").getJSONObject(0).getJSONObject("value");
            assertEquals("text", value.getString("kind"));
            assertEquals("猫", value.getString("value"));
        }
    }

    @Test public void workbookSaveAsOwnsItsSourceAfterDeletionOrReplacement() throws Exception {
        for (String changedSource : new String[]{"deleted", "replaced"}) {
            File source = new File(directory, "source-" + changedSource + ".xlsx");
            File saved = new File(directory, "saved-" + changedSource + ".xlsx");
            try (NativeDocument book = new NativeDocument(DesktopCoreNative.selfOfficeCreateWorkbook(source.getAbsolutePath(), "Sheet1"))) {
                setCell(book, "A1", "text", "source & 猫");
                book.execute(new JSONObject().put("action", "save_to").put("path", saved.getAbsolutePath()));
                if ("deleted".equals(changedSource)) {
                    assertTrue(source.delete());
                } else {
                    try (FileOutputStream output = new FileOutputStream(source)) {
                        output.write("external replacement".getBytes(StandardCharsets.UTF_8));
                    }
                }
                setCell(book, "A1", "number", 9);
                book.execute(new JSONObject().put("action", "save"));
                book.execute(new JSONObject().put("action", "undo"));
                JSONObject result = book.execute(new JSONObject().put("action", "save"));
                assertEquals(saved.getAbsolutePath(), result.getString("path"));
                assertFalse(result.getBoolean("dirty"));
                assertTrue(result.getBoolean("canRedo"));
            }
            try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(saved.getAbsolutePath()))) {
                JSONObject value = reopened.query(cells("A1", "A1")).getJSONArray("cells").getJSONObject(0).getJSONObject("value");
                assertEquals("text", value.getString("kind"));
                assertEquals("source & 猫", value.getString("value"));
            }
        }
    }

    private void textRoundtrip(String format, String part) throws Exception {
        File output = new File(directory, "文档猫." + format);
        long closed;
        try (NativeDocument first = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format));
             NativeDocument second = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
            closed = first.id;
            JSONObject changed = first.execute(new JSONObject().put("action", "replace_run_text")
                .put("paragraph", 0).put("run", 0).put("text", "猫 & Ω 😀"));
            assertTrue(changed.getBoolean("dirty"));
            // A mutation does not send the whole document back across JNI.
            assertFalse(changed.has("paragraphs"));
            first.execute(new JSONObject().put("action", "append_paragraph").put("text", "第二段"));
            first.execute(new JSONObject().put("action", "insert_paragraph_before")
                .put("paragraph", 1).put("text", "前插"));
            first.execute(new JSONObject().put("action", "remove_paragraph").put("paragraph", 2));
            JSONObject page = first.query(paragraphs(1, 1));
            assertEquals(2, page.getInt("total"));
            assertEquals(1, page.getJSONArray("paragraphs").length());
            assertEquals("前插", text(page, 0));
            assertEquals(1, second.query(paragraphs(0, 1)).getInt("total"));
            assertFalse(second.query(info()).getBoolean("dirty"));
            assertEquals("", text(second.query(paragraphs(0, 1)), 0));
            assertFalse(first.execute(new JSONObject().put("action", "save_to")
                .put("path", output.getAbsolutePath())).getBoolean("dirty"));
            assertEquals(output.getAbsolutePath(), first.query(info()).getString("path"));
        }
        assertTrue(output.length() > 0);
        try (ZipFile archive = new ZipFile(output)) {
            assertNotNull(archive.getEntry(part));
        }
        assertThrows(IllegalArgumentException.class,
            () -> DesktopCoreNative.selfOfficeQuery(closed, info().toString()));
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(output.getAbsolutePath()))) {
            assertTrue(reopened.id > closed);
            JSONObject page = reopened.query(paragraphs(0, 10));
            assertEquals(2, page.getInt("total"));
            assertEquals("猫 & Ω 😀", reopened
                .query(new JSONObject().put("query", "paragraph_text").put("paragraph", 0))
                .getString("text"));
            assertEquals("前插", text(page, 1));
            assertFalse(reopened.query(info()).getBoolean("dirty"));
        }
    }

    @Test public void xlsxViewportFormulaAndClearRoundtripThroughJni() throws Exception {
        File output = new File(directory, "表格.xlsx");
        try (NativeDocument book = new NativeDocument(
                DesktopCoreNative.selfOfficeCreateWorkbook(output.getAbsolutePath(), "Sheet1"))) {
            setCell(book, "a1", "number", 12);
            setCell(book, "B1", "formula", "A1*2");
            setCell(book, "C20", "text", "outside");
            JSONArray cells = book.query(cells("a1", "b2")).getJSONArray("cells");
            assertEquals(2, cells.length());
            assertEquals(24.0, book.query(new JSONObject().put("query", "evaluate")
                .put("sheet", "Sheet1").put("reference", "B1")).getDouble("value"), 0.0);
            assertFalse(book.execute(new JSONObject().put("action", "save")).getBoolean("dirty"));
            assertThrows(IllegalArgumentException.class,
                () -> book.query(cells("B2", "A1")));
            assertFalse(book.query(info()).getBoolean("dirty"));
            byte[] saved = readFile(output);
            assertThrows(IllegalArgumentException.class,
                () -> DesktopCoreNative.selfOfficeCreateWorkbook(output.getAbsolutePath(), "Other"));
            assertArrayEquals(saved, readFile(output));
        }
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(output.getAbsolutePath()))) {
            JSONObject sheet = reopened.query(new JSONObject().put("query", "sheets"))
                .getJSONArray("sheets").getJSONObject(0);
            assertEquals("xl/worksheets/sheet1.xml", sheet.getString("id"));
            assertEquals("Sheet1", sheet.getString("name"));
            JSONArray computed = reopened.query(new JSONObject().put("query", "computed_cells")
                .put("sheet", sheet.getString("id")).put("start", "A1").put("end", "B1"))
                .getJSONArray("cells");
            JSONObject formula = null;
            for (int i = 0; i < computed.length(); i++) {
                JSONObject cell = computed.getJSONObject(i);
                if ("B1".equals(cell.getString("address"))) formula = cell;
            }
            assertNotNull("computed formula B1", formula);
            assertEquals("24", formula.getString("display"));
            assertEquals("=A1*2", formula.getString("editText"));
            reopened.execute(new JSONObject().put("action", "set_cell").put("sheet", "Sheet1")
                .put("reference", "A1").put("value", new JSONObject().put("kind", "blank")));
            JSONArray cleared = reopened.query(cells("A1", "B2")).getJSONArray("cells");
            assertEquals(2, cleared.length());
            assertEquals("blank", cleared.getJSONObject(0).getJSONObject("value").getString("kind"));
            reopened.execute(new JSONObject().put("action", "save"));
        }
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(output.getAbsolutePath()))) {
            JSONArray saved = reopened.query(cells("A1", "B2")).getJSONArray("cells");
            assertEquals(1, saved.length());
            assertEquals("B1", saved.getJSONObject(0).getString("address"));
            assertEquals("A1*2", saved.getJSONObject(0).getJSONObject("value").getString("value"));
            assertEquals("outside", reopened.query(cells("C20", "C20")).getJSONArray("cells")
                .getJSONObject(0).getJSONObject("value").getString("value"));
        }
        try (ZipFile archive = new ZipFile(output)) {
            assertNotNull(archive.getEntry("xl/worksheets/sheet1.xml"));
        }
    }

    @Test public void prefixOnlyWorkbookWritesNamespaceCorrectRowsAndCells() throws Exception {
        File template = new File(directory, "prefix-template.xlsx");
        File source = new File(directory, "prefix-source.xlsx");
        File saved = new File(directory, "prefix-saved.xlsx");
        String ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        try (NativeDocument blank = new NativeDocument(
                DesktopCoreNative.selfOfficeCreateWorkbook(template.getAbsolutePath(), "Sheet1"))) {
        }
        replaceDocumentParts(template, source, Collections.singletonMap("xl/worksheets/sheet1.xml",
                "<x:worksheet xmlns:x=\"" + ns + "\"><x:sheetData/></x:worksheet>"));
        try (NativeDocument book = new NativeDocument(DesktopCoreNative.selfOfficeOpen(source.getAbsolutePath()))) {
            setCell(book, "A1", "text", "猫");
            book.execute(new JSONObject().put("action", "save_to").put("path", saved.getAbsolutePath()));
        }
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document sheet;
        try (ZipFile archive = new ZipFile(saved);
             InputStream input = archive.getInputStream(archive.getEntry("xl/worksheets/sheet1.xml"))) {
            sheet = factory.newDocumentBuilder().parse(input);
        }
        for (String localName : new String[]{"worksheet", "row", "c", "is", "t"}) {
            NodeList nodes = sheet.getElementsByTagNameNS(ns, localName);
            assertTrue(localName + " missing from saved worksheet", nodes.getLength() > 0);
            assertEquals(ns, ((Element) nodes.item(0)).getNamespaceURI());
        }
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(saved.getAbsolutePath()))) {
            JSONObject value = reopened.query(cells("A1", "A1")).getJSONArray("cells")
                    .getJSONObject(0).getJSONObject("value");
            assertEquals("text", value.getString("kind"));
            assertEquals("猫", value.getString("value"));
        }
    }

    @Test public void workbookCellMetadataSurvivesTypeChangesAndUndoSave() throws Exception {
        File template = new File(directory, "meta-template.xlsx");
        File source = new File(directory, "meta-source.xlsx");
        File textSaved = new File(directory, "meta-text.xlsx");
        File undone = new File(directory, "meta-undone.xlsx");
        File redone = new File(directory, "meta-redone.xlsx");
        File blank = new File(directory, "meta-blank.xlsx");
        String ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        String ext = "urn:test";
        try (NativeDocument ignored = new NativeDocument(
                DesktopCoreNative.selfOfficeCreateWorkbook(template.getAbsolutePath(), "Sheet1"))) {
        }
        String xml = "<x:worksheet xmlns:x=\"" + ns + "\" xmlns:e=\"" + ext + "\""
                + " xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\" mc:Ignorable=\"e\">"
                + "<x:sheetData><x:row r=\"1\"><x:c r=\"A1\" s=\"0\" cm=\"7\" vm=\"8\" ph=\"1\""
                + " e:t=\"foreign\" e:note=\"a &gt; b\">"
                + "<x:v>12</x:v><e:v>opaque</e:v>"
                + "<x:extLst><x:ext uri=\"urn:test:payload\"><e:payload>keep-me</e:payload></x:ext></x:extLst>"
                + "</x:c></x:row></x:sheetData></x:worksheet>";
        replaceDocumentParts(template, source, Collections.singletonMap("xl/worksheets/sheet1.xml", xml));
        try (NativeDocument book = new NativeDocument(DesktopCoreNative.selfOfficeOpen(source.getAbsolutePath()))) {
            assertCell(book, "number", 12.0);
            setCell(book, "A1", "text", "猫");
            book.execute(new JSONObject().put("action", "save_to").put("path", textSaved.getAbsolutePath()));
            assertTrue(book.execute(new JSONObject().put("action", "undo")).getBoolean("dirty"));
            book.execute(new JSONObject().put("action", "save_to").put("path", undone.getAbsolutePath()));
            assertTrue(book.execute(new JSONObject().put("action", "redo")).getBoolean("dirty"));
            book.execute(new JSONObject().put("action", "save_to").put("path", redone.getAbsolutePath()));
            book.execute(new JSONObject().put("action", "set_cell").put("sheet", "Sheet1")
                    .put("reference", "A1").put("value", new JSONObject().put("kind", "blank")));
            book.execute(new JSONObject().put("action", "save_to").put("path", blank.getAbsolutePath()));
        }
        for (File file : new File[]{textSaved, undone, redone, blank}) assertA1Metadata(file, ns, ext);
        assertSavedCell(textSaved, "text", "猫");
        assertSavedCell(undone, "number", 12.0);
        assertSavedCell(redone, "text", "猫");
        assertSavedCell(blank, "blank", null);
    }

    private static void assertSavedCell(File file, String kind, Object expected) throws Exception {
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(file.getAbsolutePath()))) {
            assertCell(reopened, kind, expected);
        }
    }

    private static void assertCell(NativeDocument document, String kind, Object expected) throws Exception {
        JSONArray found = document.query(cells("A1", "A1")).getJSONArray("cells");
        assertEquals("A1 must stay present", 1, found.length());
        JSONObject cell = found.getJSONObject(0);
        assertEquals("style must survive", 0, cell.optInt("style", -1));
        JSONObject value = cell.getJSONObject("value");
        assertEquals(kind, value.getString("kind"));
        if (expected == null) {
            assertFalse("blank must not expose the foreign value", value.has("value"));
        } else if (expected instanceof Double) {
            assertEquals(((Double) expected).doubleValue(), value.getDouble("value"), 0.0);
        } else {
            assertEquals(expected, value.getString("value"));
        }
    }

    private static void assertA1Metadata(File file, String ns, String ext) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document sheet;
        try (ZipFile archive = new ZipFile(file);
             InputStream input = archive.getInputStream(archive.getEntry("xl/worksheets/sheet1.xml"))) {
            sheet = factory.newDocumentBuilder().parse(input);
        }
        Element a1 = null;
        NodeList cells = sheet.getElementsByTagNameNS(ns, "c");
        for (int index = 0; index < cells.getLength(); index++) {
            Element candidate = (Element) cells.item(index);
            if ("A1".equals(candidate.getAttribute("r"))) {
                assertNull("duplicate A1", a1);
                a1 = candidate;
            }
        }
        assertNotNull("A1 missing", a1);
        assertEquals("0", a1.getAttribute("s"));
        assertEquals("7", a1.getAttribute("cm"));
        assertEquals("8", a1.getAttribute("vm"));
        assertEquals("1", a1.getAttribute("ph"));
        assertEquals("foreign", a1.getAttributeNS(ext, "t"));
        assertEquals("a > b", a1.getAttributeNS(ext, "note"));
        Element foreignValue = child(a1, ext, "v");
        assertEquals("opaque", foreignValue.getTextContent());
        Element extLst = child(a1, ns, "extLst");
        assertEquals("keep-me", child(child(extLst, ns, "ext"), ext, "payload").getTextContent());
        assertTrue("foreign value must precede extLst", precedes(sheet, foreignValue, extLst));
        Element value = optionalChild(a1, ns, "is");
        if (value == null) value = optionalChild(a1, ns, "v");
        if (value != null) assertTrue("value must precede extLst", precedes(sheet, value, extLst));
    }

    private static Element child(Element parent, String ns, String localName) {
        Element found = optionalChild(parent, ns, localName);
        if (found != null) return found;
        fail("missing " + localName + " in " + parent.getLocalName());
        return null;
    }

    private static Element optionalChild(Element parent, String ns, String localName) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.ELEMENT_NODE && ns.equals(node.getNamespaceURI())
                    && localName.equals(node.getLocalName())) return (Element) node;
        }
        return null;
    }

    private static boolean precedes(Document document, Node first, Node second) {
        NodeList elements = document.getElementsByTagName("*");
        for (int index = 0; index < elements.getLength(); index++) {
            if (elements.item(index) == first) return true;
            if (elements.item(index) == second) return false;
        }
        return false;
    }

    @Test public void selectionFormattingSurvivesNativeHistoryAndReopen() throws Exception {
        for (String format : new String[]{"docx", "odt"}) {
            File first = new File(directory, "format-first." + format);
            File undone = new File(directory, "format-undone." + format);
            File redone = new File(directory, "format-redone." + format);
            try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
                document.execute(new JSONObject().put("action", "replace_run_text")
                        .put("paragraph", 0).put("run", 0).put("text", "A😀B C"));
                JSONObject before = document.query(paragraphs(0, 1));
                JSONObject outside = styleAt(before, 0);
                assertEquals(outside.toString(), styleAt(before, 3).toString());

                applyTextStyle(document, 1, 3, 14.0);
                JSONObject styled = document.query(paragraphs(0, 1));
                assertEquals("A😀B C", paragraphText(document));
                assertFormatting(styleAt(styled, 1), 14.0);
                assertEquals("A keeps its style", outside.toString(), styleAt(styled, 0).toString());
                assertEquals("B C keeps its style", outside.toString(), styleAt(styled, 3).toString());

                long revision = document.query(info()).getLong("revision");
                boolean dirty = document.query(info()).getBoolean("dirty");
                applyTextStyle(document, 1, 3, 14.0);
                assertEquals("repeat formatting is a no-op", revision,
                        document.query(info()).getLong("revision"));
                assertEquals(dirty, document.query(info()).getBoolean("dirty"));

                document.execute(new JSONObject().put("action", "save_to")
                        .put("path", first.getAbsolutePath()));
                assertTrue(document.execute(new JSONObject().put("action", "undo")).getBoolean("dirty"));
                document.execute(new JSONObject().put("action", "save_to")
                        .put("path", undone.getAbsolutePath()));
                assertTrue(document.execute(new JSONObject().put("action", "redo")).getBoolean("dirty"));
                document.execute(new JSONObject().put("action", "save_to")
                        .put("path", redone.getAbsolutePath()));

                JSONObject snapshot = document.query(info());
                assertThrows(IllegalArgumentException.class, () -> applyTextStyle(document, 2, 3, 14.0));
                JSONObject afterSplit = document.query(info());
                assertEquals(snapshot.getLong("revision"), afterSplit.getLong("revision"));
                assertEquals(snapshot.getBoolean("dirty"), afterSplit.getBoolean("dirty"));
                assertEquals(snapshot.getBoolean("canRedo"), afterSplit.getBoolean("canRedo"));

                assertTrue(document.execute(new JSONObject().put("action", "undo")).getBoolean("canRedo"));
                JSONObject withRedo = document.query(info());
                assertTrue(withRedo.getBoolean("canRedo"));
                assertThrows(IllegalArgumentException.class, () -> applyTextStyle(document, 0, 1, -1.0));
                JSONObject kept = document.query(info());
                assertEquals(withRedo.getLong("revision"), kept.getLong("revision"));
                assertTrue("failed edit keeps redo", kept.getBoolean("canRedo"));
                assertEquals(withRedo.getBoolean("dirty"), kept.getBoolean("dirty"));
            }
            assertFormattingOnFile(first, true, 14.0);
            assertFormattingOnFile(undone, false, 0.0);
            assertFormattingOnFile(redone, true, 14.0);
        }
    }

    private static void applyTextStyle(NativeDocument document, int start, int end, double size)
            throws Exception {
        document.execute(new JSONObject().put("action", "apply_text_style")
                .put("paragraph", 0).put("start_utf16", start).put("end_utf16", end)
                .put("style", new JSONObject().put("bold", true).put("italic", true)
                        .put("underline", true).put("strikeout", true)
                        .put("fontSizePt", size).put("fontFamily", "Noto Sans")
                        .put("colorRgb", 1193046)));
    }

    private static String paragraphText(NativeDocument document) throws Exception {
        return document.query(new JSONObject().put("query", "paragraph_text").put("paragraph", 0))
                .getString("text");
    }

    private static JSONObject styleAt(JSONObject page, int offset) throws Exception {
        JSONArray inlines = page.getJSONArray("paragraphs").getJSONObject(0).getJSONArray("inlines");
        JSONArray runs = page.getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs");
        for (int index = 0; index < inlines.length(); index++) {
            JSONObject inline = inlines.getJSONObject(index);
            if (!"text".equals(inline.getString("kind"))) continue;
            if (inline.getInt("startUtf16") <= offset && offset < inline.getInt("endUtf16")) {
                return runs.getJSONObject(inline.getInt("run")).getJSONObject("computedStyle");
            }
        }
        throw new AssertionError("no text run covers utf16 offset " + offset);
    }

    private static void assertFormatting(JSONObject style, double size) throws Exception {
        if (size == 0.0) {
            assertNotEquals("plain run must not be bold", true, style.optBoolean("bold", false));
            assertFalse(style.optBoolean("italic", false));
            return;
        }
        assertTrue(style.getBoolean("bold"));
        assertTrue(style.getBoolean("italic"));
        assertTrue(style.getBoolean("underline"));
        assertTrue(style.getBoolean("strikeout"));
        assertEquals(size, style.getDouble("fontSizePt"), 0.0);
        assertEquals("Noto Sans", style.getString("fontFamily"));
        assertEquals(1193046, style.getInt("colorRgb"));
    }

    private static void assertFormattingOnFile(File file, boolean styled, double size) throws Exception {
        try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(file.getAbsolutePath()))) {
            assertEquals("A😀B C", paragraphText(reopened));
            JSONObject page = reopened.query(paragraphs(0, 1));
            assertFormatting(styleAt(page, 1), size);
            assertFormatting(styleAt(page, 2), size);
            assertEquals(styleAt(page, 0).toString(), styleAt(page, 3).toString());
            if (!styled) {
                assertEquals("undo restores all seven fields", styleAt(page, 0).toString(),
                        styleAt(page, 1).toString());
                assertEquals(styleAt(page, 0).toString(), styleAt(page, 2).toString());
            }
        }
    }

    @Test public void styleFormattingPerformanceOnLargeDocument() throws Exception {
        File template = new File(directory, "style-template.docx");
        File large = new File(directory, "style-large-2000.docx");
        try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate("docx"))) {
            document.execute(new JSONObject().put("action", "save_to").put("path", template.getAbsolutePath()));
        }
        replaceDocumentParts(template, large,
                Collections.singletonMap("word/document.xml", largeDocumentXml(2000)));
        try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeOpen(large.getAbsolutePath()))) {
            assertEquals(2000, document.query(paragraphs(0, 1)).getInt("total"));
            for (int index = 0; index < 4; index++) styleParagraph(document, 1999, index % 2 == 0);
            double[] millis = new double[30];
            for (int index = 0; index < millis.length; index++) {
                long started = SystemClock.elapsedRealtimeNanos();
                styleParagraph(document, 1999, index % 2 == 0);
                millis[index] = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;
            }
            assertEquals("A😀B", document.query(new JSONObject().put("query", "paragraph_text")
                    .put("paragraph", 1999)).getString("text"));
            assertEquals("A😀B", text(document.query(paragraphs(0, 1)), 0));
            double[] sorted = millis.clone();
            Arrays.sort(sorted);
            JSONObject report = new JSONObject()
                    .put("operation", "apply_text_style").put("variant", "debug")
                    .put("historyEnabled", true).put("paragraphs", 2000)
                    .put("samples", millis.length)
                    .put("p50Ms", round(sorted[14]))
                    .put("p95Ms", round(sorted[28]))
                    .put("maxMs", round(sorted[29]));
            File performance = new File(InstrumentationRegistry.getInstrumentation()
                    .getTargetContext().getFilesDir(), "self-office-style-performance.json");
            try (FileOutputStream output = new FileOutputStream(performance)) {
                output.write(report.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static void styleParagraph(NativeDocument document, int paragraph, boolean bold) throws Exception {
        document.execute(new JSONObject().put("action", "apply_text_style")
                .put("paragraph", paragraph).put("start_utf16", 1).put("end_utf16", 3)
                .put("style", new JSONObject().put("bold", bold)));
    }

    @Test public void kotlinOwnerReleasesHandleAndErrorsPreserveDocument() throws Exception {
        SelfOfficeDocument document = SelfOfficeDocument.createText("docx");
        try {
            long id = document.query(info()).getLong("id");
            assertThrows(IllegalArgumentException.class,
                () -> document.execute(new JSONObject().put("action", "remove_paragraph").put("paragraph", 99)));
            assertFalse(document.query(info()).getBoolean("dirty"));
            assertThrows(IllegalArgumentException.class,
                () -> DesktopCoreNative.selfOfficeQuery(id, "broken"));
            assertEquals(id, document.query(info()).getLong("id"));
            document.close();
            assertTrue(document.isClosed());
            assertThrows(IllegalStateException.class, () -> document.query(info()));
            assertThrows(IllegalArgumentException.class,
                () -> DesktopCoreNative.selfOfficeQuery(id, info().toString()));
        } finally {
            document.close();
        }
        assertThrows(IllegalArgumentException.class, () -> DesktopCoreNative.selfOfficeCreate("pptx"));
    }

    @Test public void inlineControlsAndUtf16OffsetsSurviveJniEditSaveAndReopen() throws Exception {
        for (String format : new String[]{"docx", "odt"}) {
            File output = new File(directory, "inline." + format);
            try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
                document.execute(new JSONObject().put("action", "append_paragraph").put("text", "A😀\t B\nC"));
                JSONObject paragraph = document.query(paragraphs(1, 1)).getJSONArray("paragraphs").getJSONObject(0);
                assertEquals(8, paragraph.getInt("utf16Length"));
                JSONArray inlines = paragraph.getJSONArray("inlines");
                assertEquals("text", inlines.getJSONObject(0).getString("kind"));
                assertEquals(0, inlines.getJSONObject(0).getInt("run"));
                assertEquals(3, inlines.getJSONObject(0).getInt("endUtf16"));
                assertEquals("tab", inlines.getJSONObject(1).getString("kind"));
                assertEquals(3, inlines.getJSONObject(1).getInt("startUtf16"));
                assertEquals(4, inlines.getJSONObject(1).getInt("endUtf16"));
                JSONObject textRequest = new JSONObject().put("query", "paragraph_text").put("paragraph", 1);
                assertEquals("A😀\t B\nC", document.query(textRequest).getString("text"));
                document.execute(new JSONObject().put("action", "replace_run_text").put("paragraph", 1)
                    .put("run", 0).put("text", "Z"));
                JSONObject changed = document.query(textRequest);
                assertEquals("Z\t B\nC", changed.getString("text"));
                assertEquals(6, changed.getInt("utf16Length"));
                document.execute(new JSONObject().put("action", "save_to").put("path", output.getAbsolutePath()));
            }
            try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(output.getAbsolutePath()))) {
                JSONObject text = reopened.query(new JSONObject().put("query", "paragraph_text").put("paragraph", 1));
                assertEquals("Z\t B\nC", text.getString("text"));
                assertEquals(6, text.getInt("utf16Length"));
            }
        }
    }

    @Test public void textRangeReplaceKeepsStateAndRejectsSplitSurrogates() throws Exception {
        for (String format : new String[]{"docx", "odt"}) {
            File output = new File(directory, "range." + format);
            JSONObject textRequest = new JSONObject().put("query", "paragraph_text").put("paragraph", 1);
            try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate(format))) {
                document.execute(new JSONObject().put("action", "append_paragraph").put("text", "A😀\t B\nC"));
                assertFalse(document.execute(new JSONObject().put("action", "save_to")
                    .put("path", output.getAbsolutePath())).getBoolean("dirty"));
                JSONObject before = document.query(textRequest);
                assertEquals("A😀\t B\nC", before.getString("text"));
                long revision = before.getLong("revision");
                assertThrows(IllegalArgumentException.class, () -> document.execute(range(1, 1, 2, "x")));
                JSONObject rejected = document.query(textRequest);
                assertEquals("A😀\t B\nC", rejected.getString("text"));
                assertEquals(revision, rejected.getLong("revision"));
                assertFalse(document.query(info()).getBoolean("dirty"));

                assertTrue(document.execute(range(1, 1, 3, "猫")).getBoolean("dirty"));
                JSONObject replaced = document.query(textRequest);
                assertEquals("A猫\t B\nC", replaced.getString("text"));
                assertEquals(7, replaced.getInt("utf16Length"));
                assertFalse(document.execute(new JSONObject().put("action", "save_to")
                    .put("path", output.getAbsolutePath())).getBoolean("dirty"));
            }
            try (NativeDocument reopened = new NativeDocument(DesktopCoreNative.selfOfficeOpen(output.getAbsolutePath()))) {
                JSONObject saved = reopened.query(textRequest);
                assertEquals("A猫\t B\nC", saved.getString("text"));
                long revision = saved.getLong("revision");
                assertFalse(reopened.execute(range(1, 0, 0, "")).getBoolean("dirty"));
                JSONObject noop = reopened.query(textRequest);
                assertEquals("A猫\t B\nC", noop.getString("text"));
                assertEquals(revision, noop.getLong("revision"));
                assertFalse(reopened.query(info()).getBoolean("dirty"));
            }
        }
    }

    private static JSONObject range(int paragraph, int start, int end, String text) throws Exception {
        return new JSONObject().put("action", "replace_text_range").put("paragraph", paragraph)
            .put("start_utf16", start).put("end_utf16", end).put("text", text);
    }

    @Test public void textRangePerformanceOnLargeDocument() throws Exception {
        File template = new File(directory, "template.docx");
        try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeCreate("docx"))) {
            document.execute(new JSONObject().put("action", "save_to").put("path", template.getAbsolutePath()));
        }
        File large = new File(directory, "large-2000.docx");
        replaceDocumentParts(template, large, Collections.singletonMap("word/document.xml", largeDocumentXml(2000)));

        try (NativeDocument document = new NativeDocument(DesktopCoreNative.selfOfficeOpen(large.getAbsolutePath()))) {
            assertEquals(2000, document.query(paragraphs(0, 1)).getInt("total"));
            for (int index = 0; index < 10; index++) {
                document.execute(range(1999, 0, 1, index % 2 == 0 ? "X" : "Y"));
            }
            double[] millis = new double[100];
            for (int index = 0; index < millis.length; index++) {
                JSONObject request = range(1999, 0, 1, index % 2 == 0 ? "X" : "Y");
                long started = SystemClock.elapsedRealtimeNanos();
                document.execute(request);
                millis[index] = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;
            }
            assertEquals("Y😀B", text(document.query(paragraphs(1999, 1)), 0));
            assertEquals("A😀B", text(document.query(paragraphs(0, 1)), 0));

            double[] sorted = millis.clone();
            Arrays.sort(sorted);
            JSONObject report = new JSONObject()
                .put("p50Ms", round(sorted[49]))
                .put("p95Ms", round(sorted[94]))
                .put("maxMs", round(sorted[99]))
                .put("paragraphs", 2000)
                .put("samples", millis.length);
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            try (FileOutputStream output = new FileOutputStream(
                    new File(context.getFilesDir(), "self-office-range-performance.json"))) {
                output.write(report.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static String largeDocumentXml(int count) {
        StringBuilder xml = new StringBuilder(4096 + count * 80)
            .append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document ")
            .append("xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        for (int index = 0; index < count; index++) {
            xml.append("<w:p><w:r><w:t xml:space=\"preserve\">A😀B</w:t></w:r></w:p>");
        }
        return xml.append("<w:sectPr/></w:body></w:document>").toString();
    }

    private static void replaceDocumentParts(File source, File target, Map<String, String> replacements) throws Exception {
        try (ZipFile archive = new ZipFile(source);
             ZipOutputStream output = new ZipOutputStream(new FileOutputStream(target))) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                output.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                if (replacements.containsKey(entry.getName())) {
                    output.write(replacements.get(entry.getName()).getBytes(StandardCharsets.UTF_8));
                } else {
                    try (InputStream input = archive.getInputStream(entry)) {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                    }
                }
                output.closeEntry();
            }
        }
    }

    private static void setCell(NativeDocument document, String reference, String kind, Object value) throws Exception {
        document.execute(new JSONObject().put("action", "set_cell").put("sheet", "Sheet1")
            .put("reference", reference).put("value", new JSONObject().put("kind", kind).put("value", value)));
    }

    private static byte[] readFile(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static JSONObject info() throws Exception { return new JSONObject().put("query", "info"); }
    private static JSONObject paragraphs(int offset, int limit) throws Exception {
        return new JSONObject().put("query", "paragraphs").put("offset", offset).put("limit", limit);
    }
    private static JSONObject cells(String start, String end) throws Exception {
        return new JSONObject().put("query", "cells").put("sheet", "Sheet1").put("start", start).put("end", end);
    }
    private static String text(JSONObject page, int index) throws Exception {
        return page.getJSONArray("paragraphs").getJSONObject(index).getJSONArray("runs").getJSONObject(0).getString("text");
    }

    private static final class NativeDocument implements AutoCloseable {
        final long id;
        NativeDocument(long id) { assertTrue(id > 0); this.id = id; }
        JSONObject query(JSONObject request) throws Exception {
            return new JSONObject(DesktopCoreNative.selfOfficeQuery(id, request.toString()));
        }
        JSONObject execute(JSONObject request) throws Exception {
            return new JSONObject(DesktopCoreNative.selfOfficeExecute(id, request.toString()));
        }
        @Override public void close() { DesktopCoreNative.selfOfficeClose(id); }
    }
}
