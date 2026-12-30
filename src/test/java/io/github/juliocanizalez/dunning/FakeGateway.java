package io.github.juliocanizalez.dunning;

import io.github.juliocanizalez.dunning.cases.DunningCase;
import io.github.juliocanizalez.dunning.charging.ChargeResult;
import io.github.juliocanizalez.dunning.charging.PaymentGateway;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

public class FakeGateway implements PaymentGateway {

  private final List<String> keys = new CopyOnWriteArrayList<>();
  private volatile Function<DunningCase, ChargeResult> behaviour;

  public void reset() {
    keys.clear();
    behaviour = c -> ChargeResult.APPROVED;
  }

  public void respond(Function<DunningCase, ChargeResult> next) {
    behaviour = next;
  }

  public List<String> keys() {
    return List.copyOf(keys);
  }

  @Override
  public ChargeResult charge(String idempotencyKey, DunningCase dunningCase) {
    keys.add(idempotencyKey);
    return behaviour.apply(dunningCase);
  }
}
