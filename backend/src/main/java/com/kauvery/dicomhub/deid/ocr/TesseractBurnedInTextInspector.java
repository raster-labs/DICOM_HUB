package com.kauvery.dicomhub.deid.ocr;

import com.kauvery.dicomhub.deid.spi.BurnedInTextInspector;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.viewer.DicomSliceRenderService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.springframework.stereotype.Component;

/**
 * Feature #11: Pixel-Level OCR Burned-In PHI Detection Inspector (FR-14).
 * - Activated per DeidProfile when ocrPixelScanEnabled=true.
 * - Renders uncompressed/compressed DICOM frame in memory and pipes PNG bytes directly to Tesseract TSV.
 * - Whitelists clinical orientation markers (L, R, PA, AP, LAT, SUPINE, etc.).
 * - Flags burned-in patient text with exact (x, y, w, h) pixel bounding boxes for targeted redaction.
 * - Fails CLOSED if ocrPixelScanEnabled=true and the OCR binary is unavailable or fails.
 */
@Component
public class TesseractBurnedInTextInspector implements BurnedInTextInspector {

    private final DicomSliceRenderService sliceRenderService;
    private volatile OcrEngineRunner ocrEngineRunner;

    public TesseractBurnedInTextInspector(
            DicomSliceRenderService sliceRenderService,
            OcrEngineRunner ocrEngineRunner) {
        this.sliceRenderService = sliceRenderService;
        this.ocrEngineRunner = ocrEngineRunner;
    }

    /** Allows deterministic OCR runner substitution in automated test suites. */
    public void setOcrEngineRunner(OcrEngineRunner runner) {
        this.ocrEngineRunner = runner;
    }

    public OcrEngineRunner getOcrEngineRunner() {
        return this.ocrEngineRunner;
    }

    @Override
    public InspectionResult inspect(InstanceRecord instance, Attributes dataset) {
        return InspectionResult.ok();
    }

    @Override
    public InspectionResult inspect(InstanceRecord instance, Attributes dataset, DeidProfile profile) {
        if (profile == null || !profile.isOcrPixelScanEnabled()) {
            return InspectionResult.ok();
        }
        if (dataset == null && (instance == null || instance.getOriginalRepoPath() == null)) {
            return InspectionResult.ok();
        }

        try {
            byte[] pngBytes = renderForOcr(instance, dataset);
            if (pngBytes == null || pngBytes.length == 0) {
                return InspectionResult.ok();
            }

            String tsvOutput = ocrEngineRunner.runTsvOcr(pngBytes);
            List<PixelBoundingBox> phiBoxes = parseAndFilterTsv(
                    tsvOutput,
                    profile.getOcrConfidenceThreshold(),
                    parseWhitelist(profile.getOcrSafeMarkersWhitelist()));

            if (!phiBoxes.isEmpty()) {
                String sample = phiBoxes.stream()
                        .map(PixelBoundingBox::detectedText)
                        .limit(5)
                        .reduce((a, b) -> a + " " + b)
                        .orElse("text");
                return InspectionResult.blockedWithBoxes(
                        "FR-14 OCR Blocked: Detected " + phiBoxes.size()
                                + " burned-in pixel text region(s) [sample: '" + sample + "']",
                        phiBoxes);
            }
            return InspectionResult.ok();
        } catch (Exception ex) {
            // Fail-Closed invariant: if OCR is enabled and engine fails, NEVER pass silently
            return InspectionResult.blocked(
                    "FR-14 Fail-Closed: Pixel OCR engine unavailable or failed (" + ex.getMessage() + ")");
        }
    }

    private byte[] renderForOcr(InstanceRecord instance, Attributes dataset) throws Exception {
        if (instance != null && instance.getOriginalRepoPath() != null) {
            Path p = Path.of(instance.getOriginalRepoPath());
            if (Files.exists(p)) {
                return sliceRenderService.renderInstanceToPng("ocr-" + instance.getId(), p, "DEFAULT", null, null, false, 0);
            }
        }
        if (dataset != null && dataset.containsValue(Tag.PixelData)) {
            int rows = dataset.getInt(Tag.Rows, 0);
            int cols = dataset.getInt(Tag.Columns, 0);
            if (rows > 0 && cols > 0) {
                byte[] raw = dataset.getBytes(Tag.PixelData);
                int bits = dataset.getInt(Tag.BitsAllocated, 8);
                BufferedImage img = new BufferedImage(cols, rows, BufferedImage.TYPE_BYTE_GRAY);
                if (bits <= 8) {
                    for (int y = 0; y < rows; y++) {
                        for (int x = 0; x < cols; x++) {
                            int idx = y * cols + x;
                            int v = idx < raw.length ? (raw[idx] & 0xFF) : 0;
                            img.getRaster().setSample(x, y, 0, v);
                        }
                    }
                } else {
                    for (int y = 0; y < rows; y++) {
                        for (int x = 0; x < cols; x++) {
                            int idx = (y * cols + x) * 2;
                            int v = idx + 1 < raw.length ? ((raw[idx] & 0xFF) | ((raw[idx + 1] & 0xFF) << 8)) : 0;
                            img.getRaster().setSample(x, y, 0, Math.min(255, v >> 4));
                        }
                    }
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", baos);
                return baos.toByteArray();
            }
        }
        return null;
    }

    public static List<PixelBoundingBox> parseAndFilterTsv(
            String tsv, double minConfidence, Set<String> safeMarkersWhitelist) {
        List<PixelBoundingBox> detected = new ArrayList<>();
        if (tsv == null || tsv.isBlank()) {
            return detected;
        }
        String[] lines = tsv.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("level\t")) {
                continue;
            }
            String[] cols = line.split("\t", -1);
            if (cols.length < 12) {
                continue;
            }
            try {
                int left = Integer.parseInt(cols[6].trim());
                int top = Integer.parseInt(cols[7].trim());
                int width = Integer.parseInt(cols[8].trim());
                int height = Integer.parseInt(cols[9].trim());
                double conf = Double.parseDouble(cols[10].trim());
                String text = cols[11].trim();
                if (text.isEmpty() || conf < minConfidence || width <= 0 || height <= 0) {
                    continue;
                }
                String normalized = text.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
                if (normalized.isEmpty()) {
                    continue;
                }
                // Whitelist single-letter anatomical orientation markers & configured clinical labels
                if (safeMarkersWhitelist.contains(normalized)) {
                    continue;
                }
                if (normalized.length() == 1 && !Character.isDigit(normalized.charAt(0))) {
                    continue;
                }
                detected.add(new PixelBoundingBox(left, top, width, height, text, conf));
            } catch (NumberFormatException ignored) {
            }
        }
        return detected;
    }

    private static Set<String> parseWhitelist(String raw) {
        Set<String> set = new HashSet<>();
        if (raw != null && !raw.isBlank()) {
            Arrays.stream(raw.split("[,;\\s]+"))
                    .map(s -> s.trim().toUpperCase(Locale.ROOT))
                    .filter(s -> !s.isEmpty())
                    .forEach(set::add);
        }
        return set;
    }
}
