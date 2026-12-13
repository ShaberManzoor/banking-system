package com.banking.accountservice.service;

import java.math.BigDecimal;
import java.security.SecureRandom;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.banking.accountservice.dto.AccountResponse;
import com.banking.accountservice.dto.CreateAccountRequest;
import com.banking.accountservice.entity.Account;
import com.banking.accountservice.entity.AccountStatus;
import com.banking.accountservice.entity.AccountType;
import com.banking.accountservice.entity.ProcessedOperation;
import com.banking.accountservice.exception.AccountNotActiveException;
import com.banking.accountservice.exception.AccountNotFoundException;
import com.banking.accountservice.exception.DuplicateAccountException;
import com.banking.accountservice.exception.InsufficientFundsException;
import com.banking.accountservice.exception.InvalidAmountException;
import com.banking.accountservice.repository.AccountRepository;
import com.banking.accountservice.repository.ProcessedOperationRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class AccountService {

	private final AccountRepository accountRepository;
	private final ProcessedOperationRepository processedOperationRepository;

	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	@Transactional
	public AccountResponse createAccount(CreateAccountRequest request) {
		String email = request.getEmail();
		log.info("Creating account for holder");

		if (accountRepository.existsByEmail(email)) {
			throw new DuplicateAccountException(email);
		}
		validateAmount(request.getInitialDeposit());

		Account account = Account.builder()
				.accountHolderName(request.getAccountHolderName())
				.email(email)
				.phone(request.getPhone())
				.accountType(request.getAccountType())
				.status(AccountStatus.ACTIVE)
				.balance(request.getInitialDeposit())
				.accountNumber(generateAccountNumber())
				.dailyTransactionLimit(
						request.getAccountType() == AccountType.SAVINGS
								? new BigDecimal("100000")
								: new BigDecimal("500000"))
				.build();

		accountRepository.save(account);
		log.info("Account created: {}", account.getAccountNumber());
		return mapToResponse(account);
	}

	@Transactional(readOnly = true)
	public AccountResponse getAccount(String accountNumber) {
		return mapToResponse(find(accountNumber));
	}

	@Transactional(readOnly = true)
	public BigDecimal getBalance(String accountNumber) {
		return find(accountNumber).getBalance();
	}

	@Transactional
	public void blockAccount(String accountNumber) {
		Account account = lock(accountNumber);
		account.setStatus(AccountStatus.BLOCKED);
		accountRepository.save(account);
		log.info("Account blocked: {}", accountNumber);
	}

	/**
	 * Debits an account. The account row is locked first, so concurrent debits are serialised and the balance
	 * check cannot be raced. If {@code idempotencyKey} was already applied the call is a no-op.
	 */
	@Transactional
	public void deductBalance(String accountNumber, BigDecimal amount, String idempotencyKey) {
		validateAmount(amount);
		Account account = lock(accountNumber);

		if (alreadyApplied(idempotencyKey)) {
			return;
		}
		if (account.getStatus() != AccountStatus.ACTIVE) {
			throw new AccountNotActiveException(accountNumber);
		}
		if (account.getBalance().compareTo(amount) < 0) {
			throw new InsufficientFundsException(accountNumber);
		}

		account.setBalance(account.getBalance().subtract(amount));
		accountRepository.save(account);
		markApplied(idempotencyKey);
		log.info("Debited {} from account {}", amount, accountNumber);
	}

	/**
	 * Credits an account. {@code compensates} (optional) names the operation being undone: if that operation was
	 * never applied there is nothing to reverse and the call is a no-op, which makes refunds safe to retry and
	 * safe to issue when it is unknown whether the original debit happened.
	 */
	@Transactional
	public void creditBalance(String accountNumber, BigDecimal amount, String idempotencyKey, String compensates) {
		validateAmount(amount);
		Account account = lock(accountNumber);

		if (alreadyApplied(idempotencyKey)) {
			return;
		}
		if (compensates != null && !processedOperationRepository.existsById(compensates)) {
			log.info("Nothing to compensate: operation {} was never applied", compensates);
			return;
		}

		account.setBalance(account.getBalance().add(amount));
		accountRepository.save(account);
		markApplied(idempotencyKey);
		log.info("Credited {} to account {}", amount, accountNumber);
	}

	private boolean alreadyApplied(String idempotencyKey) {
		if (idempotencyKey != null && processedOperationRepository.existsById(idempotencyKey)) {
			log.info("Duplicate operation ignored: {}", idempotencyKey);
			return true;
		}
		return false;
	}

	private void markApplied(String idempotencyKey) {
		if (idempotencyKey != null) {
			processedOperationRepository.save(new ProcessedOperation(idempotencyKey));
		}
	}

	private void validateAmount(BigDecimal amount) {
		if (amount == null || amount.signum() <= 0) {
			throw new InvalidAmountException("Amount must be positive");
		}
		if (amount.stripTrailingZeros().scale() > 2) {
			throw new InvalidAmountException("Amount cannot have more than 2 decimal places");
		}
	}

	private Account find(String accountNumber) {
		return accountRepository.findByAccountNumber(accountNumber)
				.orElseThrow(() -> new AccountNotFoundException(accountNumber));
	}

	private Account lock(String accountNumber) {
		return accountRepository.findByAccountNumberForUpdate(accountNumber)
				.orElseThrow(() -> new AccountNotFoundException(accountNumber));
	}

	private AccountResponse mapToResponse(Account account) {
		AccountResponse response = new AccountResponse();
		response.setId(account.getId());
		response.setAccountNumber(account.getAccountNumber());
		response.setAccountHolderName(account.getAccountHolderName());
		response.setEmail(account.getEmail());
		response.setPhone(account.getPhone());
		response.setStatus(account.getStatus());
		response.setAccountType(account.getAccountType());
		response.setBalance(account.getBalance());
		response.setDailyTransactionLimit(account.getDailyTransactionLimit());
		response.setCreatedAt(account.getCreatedAt());
		return response;
	}

	// Unique 12-digit account number
	private String generateAccountNumber() {
		String accountNumber;
		do {
			accountNumber = String.format("%012d", SECURE_RANDOM.nextLong(1_000_000_000_000L));
		} while (accountRepository.existsByAccountNumber(accountNumber));
		return accountNumber;
	}
}
