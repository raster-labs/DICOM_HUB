package com.kauvery.dicomhub.validation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import org.springframework.stereotype.Component;

/**
 * Pure-Java binary clinical validation statistics engine (Feature #1).
 * Computes ROC curve points, trapezoidal AUC, Accuracy, Sensitivity, Specificity,
 * PPV, NPV, F1, Prevalence, and 2x2 Confusion Matrix at any operating threshold.
 */
@Component
public class ValidationMetricsCalculator {

    public record CaseScore(int gtLabel, double predScore) {}

    public record ConfusionMatrixDto(int tp, int fp, int tn, int fn) {}

    public record RocPointDto(double fpr, double tpr, Double threshold) {}

    public record ValidationMetricsDto(
            int n,
            int positives,
            int negatives,
            Double prevalence,
            double threshold,
            Double auc,
            Double accuracy,
            Double sensitivity,
            Double specificity,
            Double ppv,
            Double npv,
            Double f1,
            ConfusionMatrixDto confusion,
            List<RocPointDto> roc
    ) {}

    public ValidationMetricsDto compute(List<CaseScore> cases, double threshold) {
        if (cases == null || cases.isEmpty()) {
            return new ValidationMetricsDto(
                    0, 0, 0, null, threshold, null, null, null, null, null, null, null,
                    new ConfusionMatrixDto(0, 0, 0, 0), List.of());
        }

        double clampedThreshold = Math.max(0.0, Math.min(1.0, threshold));
        int tp = 0;
        int fp = 0;
        int tn = 0;
        int fn = 0;
        int totalPos = 0;
        int totalNeg = 0;

        for (CaseScore c : cases) {
            boolean gtPos = c.gtLabel() == 1;
            boolean predPos = c.predScore() >= clampedThreshold;
            if (gtPos) {
                totalPos++;
                if (predPos) {
                    tp++;
                } else {
                    fn++;
                }
            } else {
                totalNeg++;
                if (predPos) {
                    fp++;
                } else {
                    tn++;
                }
            }
        }

        Double aucVal = null;
        List<RocPointDto> rocPoints = new ArrayList<>();

        if (totalPos > 0 && totalNeg > 0) {
            TreeSet<Double> uniqueThresholds = new TreeSet<>(Comparator.reverseOrder());
            for (CaseScore c : cases) {
                uniqueThresholds.add(c.predScore());
            }

            rocPoints.add(new RocPointDto(0.0, 0.0, null));
            for (Double t : uniqueThresholds) {
                int tTp = 0;
                int tFp = 0;
                for (CaseScore c : cases) {
                    if (c.predScore() >= t) {
                        if (c.gtLabel() == 1) {
                            tTp++;
                        } else {
                            tFp++;
                        }
                    }
                }
                double tpr = (double) tTp / totalPos;
                double fpr = (double) tFp / totalNeg;
                RocPointDto last = rocPoints.getLast();
                if (Math.abs(last.fpr() - fpr) > 1e-9 || Math.abs(last.tpr() - tpr) > 1e-9) {
                    rocPoints.add(new RocPointDto(round4(fpr), round4(tpr), round4(t)));
                }
            }
            RocPointDto end = rocPoints.getLast();
            if (Math.abs(end.fpr() - 1.0) > 1e-9 || Math.abs(end.tpr() - 1.0) > 1e-9) {
                rocPoints.add(new RocPointDto(1.0, 1.0, 0.0));
            }

            double area = 0.0;
            for (int i = 1; i < rocPoints.size(); i++) {
                RocPointDto prev = rocPoints.get(i - 1);
                RocPointDto curr = rocPoints.get(i);
                area += (curr.fpr() - prev.fpr()) * (curr.tpr() + prev.tpr()) / 2.0;
            }
            aucVal = round4(area);
        }

        int n = cases.size();
        return new ValidationMetricsDto(
                n,
                totalPos,
                totalNeg,
                safeDiv(totalPos, n),
                round4(clampedThreshold),
                aucVal,
                safeDiv(tp + tn, n),
                safeDiv(tp, tp + fn),
                safeDiv(tn, tn + fp),
                safeDiv(tp, tp + fp),
                safeDiv(tn, tn + fn),
                safeDiv(2 * tp, 2 * tp + fp + fn),
                new ConfusionMatrixDto(tp, fp, tn, fn),
                rocPoints);
    }

    private static Double safeDiv(int num, int den) {
        if (den == 0) {
            return null;
        }
        return round4((double) num / den);
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
