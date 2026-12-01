package io.github.fatahillah.walletledger.wallet;

import java.util.List;

/** An object, not a bare array, so fields can be added later without breaking clients. */
public record WalletListResponse(List<WalletResponse> items) {

  public WalletListResponse {
    items = List.copyOf(items);
  }
}
