package io.roomscanner.customer.identity.application;

/**
 * The account is on its way to the other shard, so its old shard takes no more changes (#97).
 * Nothing was changed, and the request can be repeated where the directory says the account is.
 */
public final class AccountMoving extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public AccountMoving() {
    super("The account is moving to the other shard");
  }
}
