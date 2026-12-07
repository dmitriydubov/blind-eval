package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.util.Optional;

public interface AccountRepository {

    Optional<Account> findById(String id);

    /** Reads the organization and holds its row lock until the transaction ends. */
    Optional<Account> lockById(String id);

    boolean insertIfAbsent(Account account);

    void updateStatus(String id, AccountStatus status);

    void updateCreditBalance(String id, Money creditBalance);
}
