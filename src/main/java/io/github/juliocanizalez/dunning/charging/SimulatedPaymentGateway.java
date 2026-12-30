package io.github.juliocanizalez.dunning.charging;

import io.github.juliocanizalez.dunning.cases.DunningCase;
import org.springframework.stereotype.Component;

@Component
class SimulatedPaymentGateway implements PaymentGateway {

  @Override
  public ChargeResult charge(String idempotencyKey, DunningCase dunningCase) {
    return dunningCase.invoiceId().endsWith("-declined")
        ? ChargeResult.DECLINED
        : ChargeResult.APPROVED;
  }
}
