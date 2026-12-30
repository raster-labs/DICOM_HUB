package com.kauvery.dicomhub.deid.ocr;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Feature #11: Default Tesseract OCR runner piping PNG image bytes directly via stdin -> stdout TSV
 * (`tesseract stdin stdout tsv --psm 11`) so zero patient pixels ever touch temporary files on disk.
 */
@Component
public class TesseractOcrEngineRunner implements OcrEngineRunner {

    private final String tesseractBinary;

    public TesseractOcrEngineRunner(
            @Value("${hub.deid.tesseract-binary:tesseract}") String tesseractBinary) {
        this.tesseractBinary = tesseractBinary;
    }

    @Override
    public String runTsvOcr(byte[] pngImageBytes) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(tesseractBinary, "stdin", "stdout", "tsv", "--psm", "11");
        pb.redirectErrorStream(false);
        Process proc = pb.start();

        try (OutputStream os = proc.getOutputStream()) {
            os.write(pngImageBytes);
            os.flush();
        }

        byte[] stdout = proc.getInputStream().readAllBytes();
        byte[] stderr = proc.getErrorStream().readAllBytes();
        boolean finished = proc.waitFor(20, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("Tesseract OCR timed out after 20s");
        }
        if (proc.exitValue() != 0) {
            throw new IOException("Tesseract OCR exited with status " + proc.exitValue()
                    + ": " + new String(stderr, StandardCharsets.UTF_8));
        }
        return new String(stdout, StandardCharsets.UTF_8);
    }
}
