package com.banking.accountservice.entity;

import java.time.LocalDateTime;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Idempotency ledger. One row per balance-changing operation that has been applied, so a retried HTTP call or a
 * redelivered Kafka message can never change a balance twice.
 */
@Entity
@Table(name = "processed_operations")
@Getter
@NoArgsConstructor
public class ProcessedOperation {

    @Id
    @Column(name = "operation_key", length = 190)
    private String operationKey;

    @CreationTimestamp
    private LocalDateTime createdAt;

    public ProcessedOperation(String operationKey) {
        this.operationKey = operationKey;
    }
}
