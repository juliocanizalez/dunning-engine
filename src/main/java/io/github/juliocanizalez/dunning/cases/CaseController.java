package io.github.juliocanizalez.dunning.cases;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

import io.github.juliocanizalez.dunning.domain.CaseState;
import io.github.juliocanizalez.dunning.domain.Trigger;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/cases")
class CaseController {

  private static final int MAX_PAGE_SIZE = 100;

  private final CaseService service;

  CaseController(CaseService service) {
    this.service = service;
  }

  @GetMapping
  CasePage list(
      @RequestParam CaseState.Name state,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size) {
    if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
      throw new ResponseStatusException(
          BAD_REQUEST, "page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE);
    }
    var found = service.page(state, page, size);
    return new CasePage(
        found.cases().stream().map(CaseView::of).toList(), page, size, found.total());
  }

  @GetMapping("/{id}")
  CaseDetail get(@PathVariable UUID id) {
    var detail = service.detail(id);
    return new CaseDetail(CaseView.of(detail.dunningCase()), detail.history());
  }

  @PostMapping("/{id}/cancel")
  CaseView cancel(@PathVariable UUID id, Principal principal) {
    return CaseView.of(service.command(id, Trigger.CANCEL, principal.getName()));
  }

  @PostMapping("/{id}/retry")
  CaseView retry(@PathVariable UUID id, Principal principal) {
    return CaseView.of(service.command(id, Trigger.FORCE_RETRY, principal.getName()));
  }

  record CasePage(List<CaseView> items, int page, int size, long total) {}

  record CaseDetail(CaseView dunningCase, List<CaseTransition> history) {}

  record CaseView(
      UUID id,
      String invoiceId,
      String subscriptionId,
      long amountMinor,
      String currency,
      CaseState.Name state,
      int attempts,
      Instant nextAttemptAt,
      Instant openedAt,
      Instant updatedAt) {

    static CaseView of(DunningCase source) {
      return new CaseView(
          source.id(),
          source.invoiceId(),
          source.subscriptionId(),
          source.amountMinor(),
          source.currency(),
          source.state().name(),
          source.state().attempts(),
          source.state() instanceof CaseState.Retrying(var _, var next) ? next : null,
          source.openedAt(),
          source.updatedAt());
    }
  }
}
