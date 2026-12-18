package io.github.jamalakhras.fennas.attachments;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

final class PdfFixtures {

    static final float TEXT_X = 100;
    static final float TEXT_BASELINE = 600;

    private PdfFixtures() {}

    private static byte[] save(PDDocument document) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (document) {
            document.save(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    static PDFont helvetica() {
        return new PDType1Font(FontName.HELVETICA);
    }

    static double width(String text, float size) {
        try {
            return helvetica().getStringWidth(text) * size / 1000;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static byte[] textPages(float size, String... lines) {
        PDDocument document = new PDDocument();
        try {
            for (String line : lines) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(helvetica(), size);
                    content.newLineAtOffset(TEXT_X, TEXT_BASELINE);
                    content.showText(line);
                    content.endText();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] blankPages(int count, PDRectangle size) {
        PDDocument document = new PDDocument();
        for (int i = 0; i < count; i++) {
            document.addPage(new PDPage(size));
        }
        return save(document);
    }

    static byte[] imagePage(BufferedImage image) {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject picture = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(picture, 50, 600, image.getWidth() / 2f, image.getHeight() / 2f);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] textAndImagePage(String line, BufferedImage image) {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject picture = LosslessFactory.createFromImage(document, image);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(helvetica(), 12);
                content.newLineAtOffset(TEXT_X, TEXT_BASELINE);
                content.showText(line);
                content.endText();
                content.drawImage(picture, 50, 300, image.getWidth() / 2f, image.getHeight() / 2f);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] scannedPages(int count, BufferedImage image) {
        PDDocument document = new PDDocument();
        try {
            PDImageXObject picture = LosslessFactory.createFromImage(document, image);
            for (int i = 0; i < count; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.drawImage(picture, 0, 0, PDRectangle.A4.getWidth(), PDRectangle.A4.getHeight());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] hiddenText() {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject cover =
                    LosslessFactory.createFromImage(document, new BufferedImage(200, 50, BufferedImage.TYPE_INT_RGB));
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(helvetica(), 12);
                content.setNonStrokingColor(1f, 1f, 1f);
                content.newLineAtOffset(50, 700);
                content.showText("white@example.com");
                content.setNonStrokingColor(0f, 0f, 0f);
                content.setRenderingMode(RenderingMode.NEITHER);
                content.newLineAtOffset(0, -50);
                content.showText("invisible@example.com");
                content.setRenderingMode(RenderingMode.FILL);
                content.newLineAtOffset(0, -50);
                content.showText("covered@example.com");
                content.endText();
                content.drawImage(cover, 40, 590, 300, 30);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] withEverythingElse() {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(helvetica(), 12);
                content.newLineAtOffset(50, 400);
                content.showText("A plain line of text");
                content.endText();
            }
            PDAcroForm form = new PDAcroForm(document);
            document.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"), helvetica());
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            PDTextField field = new PDTextField(form);
            field.setPartialName("email");
            field.setDefaultAppearance("/Helv 12 Tf 0 g");
            form.getFields().add(field);
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(150, 700, 300, 22));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            field.setValue("field@example.com");
            PDAnnotationText note = new PDAnnotationText();
            note.setContents("note@example.com");
            note.setRectangle(new PDRectangle(300, 500, 20, 20));
            page.getAnnotations().add(note);
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            PDOutlineItem bookmark = new PDOutlineItem();
            bookmark.setTitle("bookmark@example.com");
            outline.addLast(bookmark);
            document.getDocumentInformation().setTitle("title@example.com");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] fontMappedTo(String text, String firstCharacter) {
        PDDocument document = new PDDocument();
        try (InputStream in =
                PDFont.class.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDType0Font font = PDType0Font.load(document, in, false);
            String map = """
                    /CIDInit /ProcSet findresource begin 12 dict begin begincmap
                    /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                    /CMapName /Adobe-Identity-UCS def /CMapType 2 def
                    1 begincodespacerange <0000> <FFFF> endcodespacerange
                    1 beginbfrange <0000> <0FFF> <%s> endbfrange
                    endcmap CMapName currentdict /CMap defineresource pop end end
                    """.formatted(firstCharacter);
            PDStream stream = new PDStream(document, new ByteArrayInputStream(map.getBytes(StandardCharsets.US_ASCII)));
            font.getCOSObject().setItem(COSName.TO_UNICODE, stream);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(font, 26);
                content.newLineAtOffset(60, 600);
                content.showText(text);
                content.endText();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] selfReferencingForm() {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDFormXObject form = new PDFormXObject(document);
            form.setBBox(new PDRectangle(0, 0, 100, 100));
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Fm0"), form);
            form.setResources(resources);
            try (OutputStream out = form.getContentStream().createOutputStream()) {
                out.write("/Fm0 Do".getBytes(StandardCharsets.US_ASCII));
            }
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawForm(form);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] protectedWith(String user, String owner, String line) {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(helvetica(), 12);
                content.newLineAtOffset(TEXT_X, TEXT_BASELINE);
                content.showText(line);
                content.endText();
            }
            StandardProtectionPolicy policy = new StandardProtectionPolicy(owner, user, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] tinyImages(int count) {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject dot =
                    LosslessFactory.createFromImage(document, new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB));
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                for (int i = 0; i < count; i++) {
                    content.drawImage(dot, 10, 10, 4, 4);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] declaredImage(int width, int height) {
        PDDocument document = new PDDocument();
        try {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject declared = new PDImageXObject(
                    document, new ByteArrayInputStream(new byte[1]), null, width, height, 1, PDDeviceGray.INSTANCE);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(declared, 0, 0, 100, 100);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return save(document);
    }

    static byte[] withBrokenXref(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1).replaceAll("startxref\\s+\\d+", "startxref\n7");
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
