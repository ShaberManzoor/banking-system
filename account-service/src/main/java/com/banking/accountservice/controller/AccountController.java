package com.banking.accountservice.controller;

import java.math.BigDecimal;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.dto.CreateAccountRequest;
import com.banking.accountservice.service.AccountService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequestMapping("/api/v1/accounts")
@Slf4j
@RequiredArgsConstructor
public class AccountController {

	private final AccountService accountService;
	
	@PostMapping
	public ResponseEntity<AccountResponse> createAccount (
			@Valid @RequestBody CreateAccountRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(accountService.createAccount(request));
	}
	
	@GetMapping("/{accountNumber}")
	public ResponseEntity<AccountResponse> getAccount(
			@PathVariable String accountNumber) {
		return ResponseEntity.ok(accountService.getAccount(accountNumber));
	}
	
	@GetMapping("/{accountNumber}/balance")
	public ResponseEntity<BigDecimal> getBalance(
			@PathVariable String accountNumber) {
		return ResponseEntity.ok(accountService.getBalance(accountNumber));
	}
	
	@PutMapping("/{accountNumber}/block")
	public ResponseEntity<String> blockAccount(
			@PathVariable String accountNumber) {
		accountService.blockAccount(accountNumber);
		return ResponseEntity.ok("Account blocked Successfully");
	}
	
	/**
	 * Internal saga endpoint (blocked at the gateway): debit the sender.
	 * {@code idempotencyKey} makes retries safe.
	 */
	@PutMapping("/{accountNumber}/deduct")
	public ResponseEntity<String> deductBalance(
			@PathVariable String accountNumber,
			@RequestParam BigDecimal amount,
			@RequestParam(required = false) String idempotencyKey) {
		accountService.deductBalance(accountNumber, amount, idempotencyKey);
		return ResponseEntity.ok("Balance deducted successfully");
	}

	/**
	 * Internal saga endpoint (blocked at the gateway): credit the receiver, or refund the sender when
	 * {@code compensates} names the debit being undone.
	 */
	@PutMapping("/{accountNumber}/credit")
	public ResponseEntity<String> creditBalance(
			@PathVariable String accountNumber,
			@RequestParam BigDecimal amount,
			@RequestParam(required = false) String idempotencyKey,
			@RequestParam(required = false) String compensates) {
		accountService.creditBalance(accountNumber, amount, idempotencyKey, compensates);
		return ResponseEntity.ok("Balance credited successfully");
	}
}
