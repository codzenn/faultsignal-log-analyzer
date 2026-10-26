package io.faultsignal.output;

import io.faultsignal.model.Alert;
import java.io.IOException;
import java.io.Writer;

public interface AlertFormatter {
    void format(Alert alert, Writer writer) throws IOException;
}
