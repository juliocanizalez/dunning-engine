package io.github.juliocanizalez.dunning.charging;

import io.github.juliocanizalez.dunning.cases.DunningCase;

public interface PaymentGateway {

  ChargeResult charge(String idempotencyKey, DunningCase dunningCase);
}
