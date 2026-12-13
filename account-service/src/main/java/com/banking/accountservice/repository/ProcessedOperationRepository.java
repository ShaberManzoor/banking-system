package com.banking.accountservice.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.banking.accountservice.entity.ProcessedOperation;

public interface ProcessedOperationRepository extends JpaRepository<ProcessedOperation, String> {
}
