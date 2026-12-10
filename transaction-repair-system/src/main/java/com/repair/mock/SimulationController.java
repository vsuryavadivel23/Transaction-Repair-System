package com.repair.mock;

import jakarta.validation.constraints.NotBlank;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Demo controls: break / fix the external systems and create customer codes. */
@RestController
@RequestMapping("/api/simulation")
@Validated
public class SimulationController {

    private final MockExternalSystems systems;

    public SimulationController(MockExternalSystems systems) {
        this.systems = systems;
    }

    @GetMapping
    public SimulationState state() {
        return snapshot();
    }

    @PostMapping("/code-service")
    public SimulationState configureCodeService(@RequestBody CodeServiceSettings settings) {
        if (settings.outage() != null) {
            systems.setCodeServiceOutage(settings.outage());
        }
        if (settings.latencyMs() != null) {
            systems.setCodeServiceLatencyMs(settings.latencyMs());
        }
        return snapshot();
    }

    @PostMapping("/downstream")
    public SimulationState configureDownstream(@RequestBody DownstreamSettings settings) {
        if (settings.outage() != null) {
            systems.setDownstreamOutage(settings.outage());
        }
        return snapshot();
    }

    /** Simulates the manual step in the Code Admin application. */
    @PostMapping("/codes")
    public Map<String, String> createCode(@RequestBody @Validated CreateCode request) {
        String code = systems.createCode(request.customerId().trim());
        return Map.of("customerId", request.customerId().trim(), "code", code);
    }

    @PostMapping("/reset")
    public SimulationState reset() {
        systems.reset();
        return snapshot();
    }

    private SimulationState snapshot() {
        return new SimulationState(systems.isCodeServiceOutage(), systems.getCodeServiceLatencyMs(),
                systems.isDownstreamOutage(), systems.codes(), systems.downstreamRecords(),
                systems.duplicatesSuppressed());
    }

    public record CodeServiceSettings(Boolean outage, Long latencyMs) {
    }

    public record DownstreamSettings(Boolean outage) {
    }

    public record CreateCode(@NotBlank String customerId) {
    }

    public record SimulationState(boolean codeServiceOutage, long codeServiceLatencyMs, boolean downstreamOutage,
                                  Map<String, String> customerCodes,
                                  List<MockExternalSystems.DownstreamRecord> downstreamReceived,
                                  int downstreamDuplicatesSuppressed) {
    }
}
