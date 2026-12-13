package com.banking.transactionservice.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class TransferRequest {

    @NotBlank(message = "Sender Account Number is required")
    @Pattern(regexp = "\\d{12}", message = "Account number must be 12 digits")
    private String senderAccountNumber;

    @NotBlank(message = "Receiver account number is required")
    @Pattern(regexp = "\\d{12}", message = "Account number must be 12 digits")
    private String receiverAccountNumber;

    @NotNull(message = "Amount is required")
    @Positive(message = "Amount must be positive")
    @Digits(integer = 13, fraction = 2, message = "Amount supports at most 2 decimal places")
    private BigDecimal amount;

    @Size(max = 255, message = "Description is too long")
    private String description;
}
