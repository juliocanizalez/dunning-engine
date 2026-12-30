package io.github.juliocanizalez.dunning.cases;

import io.github.juliocanizalez.dunning.domain.CaseState;
import java.time.Instant;

public record CaseTransition(
    CaseState.Name from,
    CaseState.Name to,
    String cause,
    String actor,
    int attempts,
    Instant occurredAt) {}
