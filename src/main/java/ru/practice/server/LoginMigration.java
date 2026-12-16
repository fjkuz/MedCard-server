package ru.practice.server;

import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Замена дублирующего ключа на уникальный login без изменения ID. */
@Component
@DependsOnDatabaseInitialization
final class LoginMigration {
    LoginMigration(JdbcTemplate db, TransactionTemplate tx) {
        tx.executeWithoutResult(status -> {
            db.execute("LOCK TABLE users IN ACCESS EXCLUSIVE MODE");
            db.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS name varchar(80)");
            db.execute("CREATE UNIQUE INDEX IF NOT EXISTS users_login_unique ON users(login)");
            if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='users'::regclass
                    AND attname='login_key' AND NOT attisdropped)
                """, Boolean.class))) {
                if (Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM users WHERE login IS DISTINCT FROM login_key)",Boolean.class)))
                    throw new IllegalStateException("Conflicting logins, migration cancelled");
                db.execute("ALTER TABLE users DROP COLUMN login_key");
            }
        });
    }
}
