package io.faultsignal.detection;

import io.faultsignal.model.Event;
import java.util.List;
import java.util.Map;

public interface PatternDetector {
    List<Signal> detect(Event event);

    record Signal(String pattern, String target, String fingerprint, String severity,
                  int minimum, boolean dependencyFailure, boolean rootCause,
                  Map<String, Object> evidence, List<String> actions) { }
}
