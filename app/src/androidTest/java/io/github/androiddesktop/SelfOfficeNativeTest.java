package io.github.androiddesktop;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import io.github.androiddesktop.office.SelfOfficeDocument;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import java.util.zip.ZipFile;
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
            assertEquals("猫 & Ω 😀", text(page, 0));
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
            assertEquals("Sheet1", reopened.query(new JSONObject().put("query", "sheets"))
                .getJSONArray("sheets").getString(0));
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
