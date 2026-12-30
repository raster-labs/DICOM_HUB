package com.kauvery.dicomhub.deid.spi;

import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import java.util.List;
import org.dcm4che3.data.Attributes;

/**
 * Pluggable SPI for detecting burned-in text / pixel PHI risk (BRD FR-14 & ADR-05).
 * Supports both DICOM header heuristics and pixel-level OCR bounding-box localization (Feature #11).
 */
public interface BurnedInTextInspector {

    record PixelBoundingBox(int x, int y, int width, int height, String detectedText, double confidence) {}

    record InspectionResult(boolean safe, String riskReason, List<PixelBoundingBox> detectedRegions) {
        public InspectionResult(boolean safe, String riskReason) {
            this(safe, riskReason, List.of());
        }

        public static InspectionResult ok() {
            return new InspectionResult(true, null, List.of());
        }

        public static InspectionResult blocked(String reason) {
            return new InspectionResult(false, reason, List.of());
        }

        public static InspectionResult blockedWithBoxes(String reason, List<PixelBoundingBox> boxes) {
            return new InspectionResult(false, reason, boxes != null ? List.copyOf(boxes) : List.of());
        }
    }

    InspectionResult inspect(InstanceRecord instance, Attributes dataset);

    default InspectionResult inspect(InstanceRecord instance, Attributes dataset, DeidProfile profile) {
        return inspect(instance, dataset);
    }
}
