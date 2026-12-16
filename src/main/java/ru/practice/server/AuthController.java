package ru.practice.server;

import java.security.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.http.HttpStatus.*;

/** Регистрация и вход создают новую сессию на 24 часа. */
@RestController
class AuthController {
    record Credentials(String login, String password, String name) {

        void validate() {
            if (login == null || !login.matches("[a-z]{3,50}") ||
                password == null || password.isBlank() || password.length() < 8 || password.length() > 128)
                throw new ResponseStatusException(BAD_REQUEST);
        }
    }
    record Account(long id, String login, String name) {}
    record Session(String token, Account account) {}
    private final JdbcTemplate db;
    private final SecureRandom rng = new SecureRandom();
    private final Pbkdf2PasswordEncoder encoder = new Pbkdf2PasswordEncoder(
        "", 16, 600000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private final String dummy = encoder.encode(UUID.randomUUID().toString());

    AuthController(JdbcTemplate db) { this.db = db; }

    @GetMapping("/auth/login-policy")
    Map<String,String> policy() { return Map.of("pattern","[a-z]{3,50}", "name","required","credentials","enabled","courses","enabled","review","enabled"); }

    @Transactional
    @PostMapping("/auth/register")
    @ResponseStatus(CREATED)
    Session register(@RequestBody Credentials input) {
        input.validate();
        var rows = db.query("""
            INSERT INTO users(login,name,password_hash) VALUES(?,?,?)
            ON CONFLICT(login) DO NOTHING RETURNING user_id,login,name
            """, (r,i) -> new Account(r.getLong(1),r.getString(2),r.getString(3)),
            input.login(), validName(input.name()), encoder.encode(input.password()));
        if (rows.isEmpty()) throw new ResponseStatusException(CONFLICT);
        return issue(rows.get(0));
    }

    @Transactional
    @PostMapping("/auth/login")
    Session login(@RequestBody Credentials input) {
        input.validate();
        record Entry(Account account, String hash) {}
        var rows = db.query("SELECT user_id,login,name,password_hash FROM users WHERE login=?",
            (r,i) -> new Entry(new Account(r.getLong(1),r.getString(2),r.getString(3)), r.getString(4)), input.login());
        if (!encoder.matches(input.password(), rows.isEmpty() ? dummy : rows.get(0).hash()) || rows.isEmpty())
            throw new ResponseStatusException(UNAUTHORIZED);
        return issue(rows.get(0).account());
    }

    private Session issue(Account account) {
        byte[] bytes = new byte[32];
        rng.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        db.update("UPDATE users SET session_hash=?,expires_at=now()+interval '24 hours' WHERE user_id=?",
            digest(token), account.id());
        return new Session(token, account);
    }

    private String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private String sessionKey(String header) {
        if (header == null || !header.matches("Bearer [0-9a-f]{64}"))
            throw new ResponseStatusException(UNAUTHORIZED);
        return digest(header.substring(7));
    }

    private String validName(String name) {
        if (name==null || name.isBlank() || name.strip().length()>80 || name.chars().anyMatch(Character::isISOControl))
            throw new ResponseStatusException(BAD_REQUEST);
        return name.strip();
    }

    record Update(String current, String login, String password) {}

    @PostMapping("/me/credentials")
    @ResponseStatus(NO_CONTENT)
    @Transactional
    void credentials(@RequestHeader(value="Authorization",required=false) String header,
                     @RequestBody Update change) {
        Account a=me(header);
        String hash=db.queryForObject("SELECT password_hash FROM users WHERE user_id=? AND session_hash=? FOR UPDATE",
            String.class,a.id(),sessionKey(header));
        if(change.current()==null || !encoder.matches(change.current(),hash))
            throw new ResponseStatusException(FORBIDDEN);
        String login=change.login()==null?a.login():change.login();
        new Credentials(login,change.password()==null?change.current():change.password(),null).validate();
        try {
            db.update("UPDATE users SET login=?,password_hash=?,session_hash=NULL,expires_at=NULL WHERE user_id=?",
                login,change.password()==null?hash:encoder.encode(change.password()),a.id());
        } catch(org.springframework.dao.DuplicateKeyException ex) {throw new ResponseStatusException(CONFLICT);}
    }

    record Profile(String name) {}

    @PostMapping("/me/name")
    @Transactional
    Account rename(@RequestHeader(value="Authorization",required=false) String header,
                   @RequestBody Profile profile) {
        Account account=me(header);
        String name=validName(profile.name());
        db.update("UPDATE users SET name=? WHERE user_id=?",name,account.id());
        return new Account(account.id(),account.login(),name);
    }

    @GetMapping("/me")
    Account me(@RequestHeader(value="Authorization", required=false) String header) {
        return db.query("SELECT user_id,login,name FROM users WHERE session_hash=? AND expires_at>now()",
            (r,i) -> new Account(r.getLong(1),r.getString(2),r.getString(3)), sessionKey(header))
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(UNAUTHORIZED));
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(NO_CONTENT)
    void logout(@RequestHeader(value="Authorization", required=false) String header) {
        db.update("UPDATE users SET session_hash=NULL,expires_at=NULL WHERE session_hash=?",sessionKey(header));
    }
}
