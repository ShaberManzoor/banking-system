package com.banking.accountservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    private static final String ACC = "111111111111";

    @Mock AccountRepository accountRepository;
    @Mock ProcessedOperationRepository processedOperationRepository;
    @InjectMocks AccountService service;

    private Account account;

    @BeforeEach
    void setUp() {
        account = Account.builder()
                .accountNumber(ACC).status(AccountStatus.ACTIVE)
                .balance(new BigDecimal("1000.00")).accountType(AccountType.SAVINGS).build();
    }

    private void accountExists() {
        when(accountRepository.findByAccountNumberForUpdate(ACC)).thenReturn(Optional.of(account));
    }

    @Test
    void deductReducesBalanceAndRecordsOperation() {
        accountExists();
        service.deductBalance(ACC, new BigDecimal("250.00"), "debit:tx1");

        assertEquals(new BigDecimal("750.00"), account.getBalance());
        verify(processedOperationRepository).save(any(ProcessedOperation.class));
    }

    @Test
    void deductIsIdempotent() {
        accountExists();
        when(processedOperationRepository.existsById("debit:tx1")).thenReturn(true);

        service.deductBalance(ACC, new BigDecimal("250.00"), "debit:tx1");

        assertEquals(new BigDecimal("1000.00"), account.getBalance());
        verify(accountRepository, never()).save(any());
    }

    @Test
    void deductRejectsInsufficientFunds() {
        accountExists();
        assertThrows(InsufficientFundsException.class,
                () -> service.deductBalance(ACC, new BigDecimal("1000.01"), "debit:tx1"));
        assertEquals(new BigDecimal("1000.00"), account.getBalance());
    }

    @Test
    void deductRejectsBlockedAccount() {
        account.setStatus(AccountStatus.BLOCKED);
        accountExists();
        assertThrows(AccountNotActiveException.class,
                () -> service.deductBalance(ACC, BigDecimal.TEN, "debit:tx1"));
    }

    @Test
    void rejectsNonPositiveAndTooPreciseAmounts() {
        assertThrows(InvalidAmountException.class, () -> service.deductBalance(ACC, BigDecimal.ZERO, null));
        assertThrows(InvalidAmountException.class, () -> service.deductBalance(ACC, new BigDecimal("-5"), null));
        assertThrows(InvalidAmountException.class, () -> service.creditBalance(ACC, new BigDecimal("1.005"), null, null));
    }

    @Test
    void creditIsIdempotent() {
        accountExists();
        when(processedOperationRepository.existsById("credit:tx1")).thenReturn(true);

        service.creditBalance(ACC, new BigDecimal("100"), "credit:tx1", null);

        assertEquals(new BigDecimal("1000.00"), account.getBalance());
    }

    @Test
    void refundOnlyReversesADebitThatActuallyHappened() {
        accountExists();
        when(processedOperationRepository.existsById("refund:tx1")).thenReturn(false);
        when(processedOperationRepository.existsById("debit:tx1")).thenReturn(false);

        service.creditBalance(ACC, new BigDecimal("100"), "refund:tx1", "debit:tx1");

        assertEquals(new BigDecimal("1000.00"), account.getBalance());
        verify(accountRepository, never()).save(any());
    }

    @Test
    void refundCreditsWhenOriginalDebitExists() {
        accountExists();
        when(processedOperationRepository.existsById("refund:tx1")).thenReturn(false);
        when(processedOperationRepository.existsById("debit:tx1")).thenReturn(true);

        service.creditBalance(ACC, new BigDecimal("100.00"), "refund:tx1", "debit:tx1");

        assertEquals(new BigDecimal("1100.00"), account.getBalance());
    }

    @Test
    void unknownAccountThrowsNotFound() {
        when(accountRepository.findByAccountNumberForUpdate("nope")).thenReturn(Optional.empty());
        assertThrows(AccountNotFoundException.class, () -> service.blockAccount("nope"));
    }

    @Test
    void blockSetsStatus() {
        accountExists();
        service.blockAccount(ACC);
        assertEquals(AccountStatus.BLOCKED, account.getStatus());
    }

    @Test
    void createAccountRejectsDuplicateEmail() {
        when(accountRepository.existsByEmail("a@b.com")).thenReturn(true);
        CreateAccountRequest req = new CreateAccountRequest("A", "a@b.com", "9", AccountType.SAVINGS, BigDecimal.TEN);
        assertThrows(DuplicateAccountException.class, () -> service.createAccount(req));
    }

    @Test
    void createAccountAppliesDailyLimitByType() {
        when(accountRepository.existsByEmail("a@b.com")).thenReturn(false);
        when(accountRepository.existsByAccountNumber(any())).thenReturn(false);
        CreateAccountRequest req = new CreateAccountRequest("A", "a@b.com", "9", AccountType.CURRENT, BigDecimal.TEN);

        AccountResponse response = service.createAccount(req);

        assertEquals(new BigDecimal("500000"), response.getDailyTransactionLimit());
        assertEquals(AccountStatus.ACTIVE, response.getStatus());
    }
}
