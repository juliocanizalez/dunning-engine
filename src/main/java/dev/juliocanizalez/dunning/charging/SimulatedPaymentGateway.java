package dev.juliocanizalez.dunning.charging;

import dev.juliocanizalez.dunning.cases.DunningCase;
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
