package com.banking.transactionservice.dto;

/** The subset of the account service's response that the transfer saga needs. */
public record AccountSummary(String accountNumber, String status) {
}
