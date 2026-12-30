package dev.juliocanizalez.dunning.cases;

import dev.juliocanizalez.dunning.domain.CaseState;
import java.time.Instant;

public record CaseTransition(
    CaseState.Name from,
    CaseState.Name to,
    String cause,
    String actor,
    int attempts,
    Instant occurredAt) {}
