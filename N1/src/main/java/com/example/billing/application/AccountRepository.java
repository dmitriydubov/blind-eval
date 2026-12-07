package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.util.Optional;

public interface AccountRepository {

    Optional<Account> findById(String id);

    /**
     * Reads the account and takes its row lock, held until the surrounding transaction ends.
     */
    Optional<Account> lockById(String id);

    boolean insertIfAbsent(Account account);

    void updateStatus(String id, AccountStatus status);

    /**
     * Compare-and-set of the credit balance; returns {@code false} when the stored balance is not {@code expected}.
     */
    boolean updateCreditBalance(String id, Money expected, Money next);
}
