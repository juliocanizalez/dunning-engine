package io.github.juliocanizalez.dunning.domain;

public enum Trigger {
  PAYMENT_SUCCEEDED,
  CHARGE_APPROVED,
  CHARGE_DECLINED,
  CANCEL,
  FORCE_RETRY
}
