package dev.juliocanizalez.dunning.charging;

import dev.juliocanizalez.dunning.cases.DunningCase;

public interface PaymentGateway {

  ChargeResult charge(String idempotencyKey, DunningCase dunningCase);
}
