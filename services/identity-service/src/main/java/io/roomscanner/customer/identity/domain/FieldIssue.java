package io.roomscanner.customer.identity.domain;

/** One invalid request field, returned in the contract's ApiError details. */
public record FieldIssue(String field, String issue) {}
