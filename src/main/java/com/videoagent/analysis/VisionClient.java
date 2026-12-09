package com.videoagent.analysis;

import java.nio.file.Path;
import java.util.List;

/** Asks an image-capable model a question about a few video frames. Behind an interface so tests can fake it. */
public interface VisionClient {

    String describe(List<Path> frames, String prompt);

    String model();
}
