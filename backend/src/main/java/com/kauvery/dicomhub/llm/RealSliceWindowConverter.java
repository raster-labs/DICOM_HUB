package com.kauvery.dicomhub.llm;

import com.kauvery.dicomhub.llm.spi.SliceWindowConverter;
import com.kauvery.dicomhub.viewer.DicomSliceRenderService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Feature #9: Real Key-Slice Window Converter (FR-40).
 * Evenly samples up to maxSlices across a de-identified working-copy DICOM stack
 * and renders lossless HU-windowed PNG frames via DicomSliceRenderService strictly
 * from de-identified working copies (never modifying original-repo).
 */
@Component
@Primary
public class RealSliceWindowConverter implements SliceWindowConverter {

    private final DicomSliceRenderService sliceRenderService;

    public RealSliceWindowConverter(DicomSliceRenderService sliceRenderService) {
        this.sliceRenderService = sliceRenderService;
    }

    @Override
    public WindowedSliceSet convertKeySlices(
            List<Path> deidentifiedDicomFiles,
            String windowPreset,
            int maxSlices) {

        String preset = (windowPreset == null || windowPreset.isBlank()) ? "SOFT_TISSUE" : windowPreset.trim().toUpperCase();
        if (deidentifiedDicomFiles == null || deidentifiedDicomFiles.isEmpty()) {
            return new WindowedSliceSet(preset, 0, List.of());
        }

        int limit = Math.max(1, Math.min(maxSlices, deidentifiedDicomFiles.size()));
        List<Path> selectedDicoms = sampleEvenly(deidentifiedDicomFiles, limit);
        List<Path> renderedPngs = new ArrayList<>();

        Path parentDir = selectedDicoms.getFirst().getParent();
        Path outputDir = parentDir != null ? parentDir.resolve("windowed-slices-" + UUID.randomUUID().toString().substring(0, 8)) : null;

        for (int i = 0; i < selectedDicoms.size(); i++) {
            Path dcm = selectedDicoms.get(i);
            if (!Files.exists(dcm)) {
                renderedPngs.add(dcm);
                continue;
            }
            try {
                byte[] pngBytes = sliceRenderService.renderInstanceToPng(
                        "llm-" + UUID.randomUUID(), dcm, preset, null, null, false, 0);
                if (outputDir != null) {
                    Files.createDirectories(outputDir);
                    Path pngPath = outputDir.resolve(String.format("slice-%03d.png", i + 1));
                    Files.write(pngPath, pngBytes);
                    renderedPngs.add(pngPath);
                } else {
                    renderedPngs.add(dcm);
                }
            } catch (Exception ex) {
                renderedPngs.add(dcm);
            }
        }

        return new WindowedSliceSet(preset, renderedPngs.size(), renderedPngs);
    }

    public static List<Path> sampleEvenly(List<Path> input, int count) {
        if (input.size() <= count) {
            return List.copyOf(input);
        }
        if (count == 1) {
            return List.of(input.get(input.size() / 2));
        }
        List<Path> sampled = new ArrayList<>(count);
        double step = (double) (input.size() - 1) / (count - 1);
        for (int i = 0; i < count; i++) {
            int idx = (int) Math.round(i * step);
            idx = Math.max(0, Math.min(input.size() - 1, idx));
            sampled.add(input.get(idx));
        }
        return sampled;
    }
}
