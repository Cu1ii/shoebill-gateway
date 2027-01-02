package com.shoebill.reporter.api;

import com.shoebill.reporter.internal.ShoebillReporterImpl;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Public factory preserving Modulith boundary around reporter.internal.
 */
public final class ReporterModuleFactory {

    private ReporterModuleFactory() {
    }

    public static ShoebillReporter create(MeterRegistry meterRegistry, String instanceId) {
        return new ShoebillReporterImpl(meterRegistry, instanceId);
    }
}
