package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.attachments.Candidates.Source;
import io.github.jamalakhras.fennas.attachments.Candidates.Sourced;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.Writer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.jspecify.annotations.Nullable;

final class Pdfs {

    private static final int MIN_IMAGE_SIDE = 16;
    private static final int MIN_MAPPED = 10;
    private static final int MAX_UNMAPPED = 10;
    private static final double MAX_DPI = 300;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Box NO_PLACE = new Box(-1, 0, 0, 0, 0);

    private final Images images;
    private final int maxPages;
    private final boolean ocrEveryPage;

    Pdfs(Images images, int maxPages, boolean ocrEveryPage) {
        this.images = images;
        this.maxPages = maxPages;
        this.ocrEveryPage = ocrEveryPage;
    }

    List<Sourced> read(byte[] bytes, Instant deadline) {
        try (PDDocument document =
                Loader.loadPDF(bytes, "", null, null, MemoryUsageSetting.setupMainMemoryOnly(64L << 20).streamCache)) {
            return collect(document, deadline);
        } catch (InvalidPasswordException e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it is protected by a password");
        } catch (UnreadableAttachmentException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be parsed");
        }
    }

    private List<Sourced> collect(PDDocument document, Instant deadline) throws IOException {
        int pages = document.getNumberOfPages();
        if (pages > maxPages) {
            throw new UnreadableAttachmentException(
                    Reason.TOO_LARGE, "has " + pages + " pages, more than the " + maxPages + " Fennas reads");
        }
        Collector out = new Collector();
        PDFRenderer renderer = new PDFRenderer(document);
        for (int i = 0; i < pages; i++) {
            checkTime(deadline);
            PDPage page = document.getPage(i);
            TextLayer text = new TextLayer(out, i);
            text.setStartPage(i + 1);
            text.setEndPage(i + 1);
            text.writeText(document, Writer.nullWriter());
            out.endLine();
            boolean wholePage = ocrEveryPage || text.mapped < MIN_MAPPED || text.unmapped > MAX_UNMAPPED;
            new PageImages(page, i, out, deadline, !wholePage).processPage(page);
            if (wholePage) {
                checkTime(deadline);
                ocrPage(renderer, page, i, out, deadline);
            }
            annotations(page, i, out);
        }
        otherText(document, out, deadline);
        return out.words;
    }

    private void ocrPage(PDFRenderer renderer, PDPage page, int index, Collector out, Instant deadline)
            throws IOException {
        PDRectangle box = page.getCropBox();
        double longSide = Math.max(box.getWidth(), box.getHeight());
        float dpi = (float) Math.min(MAX_DPI, Images.OCR_EDGE / (longSide / 72));
        BufferedImage rendered = renderer.renderImageWithDPI(index, dpi, ImageType.GRAY);
        double scale = 72.0 / dpi;
        out.recognised(
                images.recognise(rendered, deadline),
                b -> new Box(index, b.x() * scale, b.y() * scale, b.width() * scale, b.height() * scale));
    }

    private static void annotations(PDPage page, int index, Collector out) throws IOException {
        for (PDAnnotation annotation : page.getAnnotations()) {
            String contents = annotation.getContents();
            if (contents != null) {
                out.typed(contents, within(annotation.getRectangle(), page, index));
            }
        }
    }

    private static void otherText(PDDocument document, Collector out, Instant deadline) throws IOException {
        PDDocumentInformation information = document.getDocumentInformation();
        for (String text : new String[] {
            information.getTitle(),
            information.getAuthor(),
            information.getSubject(),
            information.getKeywords(),
            information.getCreator(),
            information.getProducer()
        }) {
            out.typed(text, NO_PLACE);
        }
        PDDocumentOutline outline = document.getDocumentCatalog().getDocumentOutline();
        if (outline != null) {
            bookmarks(outline.children(), out, deadline);
        }
        PDAcroForm form = document.getDocumentCatalog().getAcroForm();
        if (form != null) {
            for (PDField field : form.getFieldTree()) {
                checkTime(deadline);
                fieldValue(document, field, out);
            }
        }
    }

    private static void bookmarks(Iterable<PDOutlineItem> items, Collector out, Instant deadline) {
        for (PDOutlineItem item : items) {
            checkTime(deadline);
            out.typed(item.getTitle(), NO_PLACE);
            bookmarks(item.children(), out, deadline);
        }
    }

    private static void fieldValue(PDDocument document, PDField field, Collector out) throws IOException {
        List<PDAnnotationWidget> widgets = field.getWidgets();
        PDPage page = widgets.isEmpty() ? null : widgets.getFirst().getPage();
        int index = page == null ? -1 : document.getPages().indexOf(page);
        Box box =
                page == null || index < 0 ? NO_PLACE : within(widgets.getFirst().getRectangle(), page, index);
        out.typed(field.getValueAsString(), box);
    }

    private static Box within(@Nullable PDRectangle rectangle, PDPage page, int index) {
        if (rectangle == null) {
            return new Box(index, 0, 0, 0, 0);
        }
        PDRectangle crop = page.getCropBox();
        return new Box(
                index,
                rectangle.getLowerLeftX() - crop.getLowerLeftX(),
                crop.getUpperRightY() - rectangle.getUpperRightY(),
                rectangle.getWidth(),
                rectangle.getHeight());
    }

    private static Stream<String> tokens(String text) {
        return WHITESPACE.splitAsStream(text.strip()).filter(token -> !token.isEmpty());
    }

    private static void checkTime(Instant deadline) {
        if (Thread.currentThread().isInterrupted() || Instant.now().isAfter(deadline)) {
            throw new UnreadableAttachmentException(Reason.OUT_OF_TIME, "ran out of time");
        }
    }

    private static final class Collector {

        private final List<Sourced> words = new ArrayList<>();
        private int line;
        private boolean lineHasWords;

        void endLine() {
            if (lineHasWords) {
                line++;
                lineHasWords = false;
            }
        }

        void typed(@Nullable String text, Box box) {
            if (text != null) {
                tokens(text).forEach(token -> add(Source.TYPED, token, box));
                endLine();
            }
        }

        void recognised(List<Word> found, UnaryOperator<Box> toPage) {
            int previous = -1;
            for (Word word : found) {
                if (word.line() != previous) {
                    endLine();
                    previous = word.line();
                }
                add(Source.PIXELS, word.text(), toPage.apply(word.box()));
            }
            endLine();
        }

        void add(Source source, String text, Box box) {
            words.add(new Sourced(new Word(text, line, box), source));
            lineHasWords = true;
        }
    }

    private static final class TextLayer extends PDFTextStripper {

        private final Collector out;
        private final int page;
        private int mapped;
        private int unmapped;

        TextLayer(Collector out, int page) throws IOException {
            this.out = out;
            this.page = page;
        }

        @Override
        protected void processTextPosition(TextPosition position) {
            String unicode = position.getUnicode();
            if (unicode == null
                    || unicode.isEmpty()
                    || unicode.indexOf('�') >= 0
                    || unicode.codePoints().anyMatch(c -> Character.getType(c) == Character.PRIVATE_USE)) {
                unmapped++;
            } else {
                mapped++;
            }
            super.processTextPosition(position);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            StringBuilder word = new StringBuilder();
            float left = Float.MAX_VALUE;
            float top = Float.MAX_VALUE;
            float right = -Float.MAX_VALUE;
            float bottom = -Float.MAX_VALUE;
            for (TextPosition position : positions) {
                String unicode = position.getUnicode();
                if (unicode == null || unicode.isBlank()) {
                    if (!word.isEmpty()) {
                        out.add(Source.TYPED, word.toString(), new Box(page, left, top, right - left, bottom - top));
                        word.setLength(0);
                        left = Float.MAX_VALUE;
                        top = Float.MAX_VALUE;
                        right = -Float.MAX_VALUE;
                        bottom = -Float.MAX_VALUE;
                    }
                    continue;
                }
                word.append(unicode);
                left = Math.min(left, position.getXDirAdj());
                top = Math.min(top, position.getYDirAdj() - position.getHeightDir());
                right = Math.max(right, position.getXDirAdj() + position.getWidthDirAdj());
                bottom = Math.max(bottom, position.getYDirAdj());
            }
            if (!word.isEmpty()) {
                out.add(Source.TYPED, word.toString(), new Box(page, left, top, right - left, bottom - top));
            }
        }

        @Override
        protected void writeLineSeparator() {
            out.endLine();
        }
    }

    private final class PageImages extends PDFGraphicsStreamEngine {

        private final PDRectangle crop;
        private final int index;
        private final Collector out;
        private final Instant deadline;
        private final boolean read;

        PageImages(PDPage page, int index, Collector out, Instant deadline, boolean read) {
            super(page);
            this.read = read;
            this.crop = page.getCropBox();
            this.index = index;
            this.out = out;
            this.deadline = deadline;
        }

        @Override
        public void drawImage(PDImage image) throws IOException {
            int width = image.getWidth();
            int height = image.getHeight();
            if (Math.min(width, height) < MIN_IMAGE_SIDE) {
                return;
            }
            if ((long) width * height > Images.MAX_PIXELS) {
                throw new UnreadableAttachmentException(
                        Reason.TOO_LARGE,
                        "holds an image of " + width + " by " + height
                                + " pixels, more than the 64,000,000 Fennas reads");
            }
            if (!read) {
                return;
            }
            checkTime(deadline);
            BufferedImage decoded = image.getImage(null, Images.subsampling(width, height));
            Matrix matrix = getGraphicsState().getCurrentTransformationMatrix().clone();
            double decodedWidth = decoded.getWidth();
            double decodedHeight = decoded.getHeight();
            out.recognised(images.recognise(decoded, deadline), b -> {
                double left = Double.MAX_VALUE;
                double top = Double.MAX_VALUE;
                double right = -Double.MAX_VALUE;
                double bottom = -Double.MAX_VALUE;
                for (double[] corner : new double[][] {
                    {b.x(), b.y()},
                    {b.x() + b.width(), b.y()},
                    {b.x(), b.y() + b.height()},
                    {b.x() + b.width(), b.y() + b.height()}
                }) {
                    Point2D point = matrix.transformPoint(
                            (float) (corner[0] / decodedWidth), (float) (1 - corner[1] / decodedHeight));
                    double x = point.getX() - crop.getLowerLeftX();
                    double y = crop.getUpperRightY() - point.getY();
                    left = Math.min(left, x);
                    top = Math.min(top, y);
                    right = Math.max(right, x);
                    bottom = Math.max(bottom, y);
                }
                return new Box(index, left, top, right - left, bottom - top);
            });
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {}

        @Override
        public void clip(int windingRule) {}

        @Override
        public void moveTo(float x, float y) {}

        @Override
        public void lineTo(float x, float y) {}

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {}

        @Override
        public Point2D getCurrentPoint() {
            return new Point2D.Float();
        }

        @Override
        public void closePath() {}

        @Override
        public void endPath() {}

        @Override
        public void strokePath() {}

        @Override
        public void fillPath(int windingRule) {}

        @Override
        public void fillAndStrokePath(int windingRule) {}

        @Override
        public void shadingFill(COSName shading) {}
    }
}
