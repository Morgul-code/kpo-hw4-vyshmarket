package ru.hse.vyshmarket.payments.account;

import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(AccountController.ACCOUNT_PATH)
public class AccountController {
    static final String ACCOUNT_PATH = "/api/payments/account";
    private static final String USER_ID_HEADER = "X-User-Id";

    private final AccountRepository accounts;

    public AccountController(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<Account> create(@RequestHeader(USER_ID_HEADER) UUID userId) {
        Account account = accounts.create(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "This user already has an account"));
        return ResponseEntity.created(URI.create(ACCOUNT_PATH)).body(account);
    }

    @GetMapping
    public Account getBalance(@RequestHeader(USER_ID_HEADER) UUID userId) {
        return accounts.find(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "This user has no account"));
    }
}
