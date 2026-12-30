package com.kauvery.dicomhub.deid.ocr;

import java.io.IOException;

/**
 * Process execution SPI for running OCR strictly on in-memory PNG bytes (zero PHI written to /tmp).
 */
public interface OcrEngineRunner {
    String runTsvOcr(byte[] pngImageBytes) throws IOException, InterruptedException;
}
