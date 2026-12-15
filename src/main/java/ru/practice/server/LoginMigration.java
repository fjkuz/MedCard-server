package ru.practice.server;

import java.util.List;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Однократная коррекция подтверждённой пары без переноса пользовательских записей. */
@Component
@DependsOnDatabaseInitialization
final class LoginMigration {
    private static final String ORIGINAL =
        "7e190a96be203526b830975ec28b4cbf905d27f237abd66cd4d9e0737c4d632f";

    LoginMigration(JdbcTemplate db, TransactionTemplate tx) {
        tx.executeWithoutResult(status -> {
            db.execute("LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE");
            List<String> names = db.queryForList("""
                SELECT login FROM users WHERE user_id IN (3,4)
                  AND encode(sha256(convert_to(login,'UTF8')),'hex')=?
                  AND login_key=CASE WHEN user_id=3 THEN login ELSE lower(login) END
                ORDER BY user_id
                """,String.class,ORIGINAL);
            if (names.size()==2) {
                String original=names.get(0).toLowerCase(java.util.Locale.ROOT);
                rename(db,4,original+"new");
                rename(db,3,original);
            }
            if (!Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='users'::regclass
                    AND conname='users_login_key_matches')
                """,Boolean.class))) {
                db.execute("""
                    ALTER TABLE users ADD CONSTRAINT users_login_key_matches
                    CHECK(login_key=lower(login)) NOT VALID
                    """);
            }
        });
    }

    private void rename(JdbcTemplate db,long id,String login) {
        int count=db.update("""
            UPDATE users SET login=?,login_key=?,session_hash=NULL,expires_at=NULL
            WHERE user_id=? AND NOT EXISTS (
              SELECT 1 FROM users WHERE user_id<>? AND (lower(login)=? OR login_key=?))
            """,login,login,id,id,login,login);
        if(count!=1) throw new IllegalStateException("Login migration conflict");
    }
}
