package ru.practice.server;

import java.sql.*;
import java.util.UUID;
import org.junit.*;
import static org.junit.Assert.*;

/** Только локальная одноразовая БД с уже применённой схемой. Каждый тест откатывает свои записи. */
public class DataTest {
    private Connection connection;
    private Statement sql;
    private long user, med, course;
    private String login;

    @Before public void init() throws SQLException {
        Assume.assumeTrue("Set MEDCARD_TEST_PASSWORD to test local PostgreSQL",
                System.getenv("MEDCARD_TEST_PASSWORD") != null);
        connection = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55457/postgres",
                "medcard",System.getenv("MEDCARD_TEST_PASSWORD"));
        connection.setAutoCommit(false);
        sql=connection.createStatement();
        login="fixture"+UUID.randomUUID().toString().replaceAll("[^a-f]","");
        user=number("INSERT INTO users(login,password_hash) VALUES('"+login+"','fixture') RETURNING user_id");
        med=number("INSERT INTO medications(user_id,name,type) VALUES("+user+",'А','Таблетки') RETURNING medication_id");
        course=number("INSERT INTO medication_courses(user_id,medication_id,dosage,dosage_unit,intake_times,start_date,periodicity,duration_type) VALUES("
                +user+","+med+",1,'шт.',ARRAY[time '08:00'],current_date,'daily','unlimited') RETURNING course_id");
    }
    @After public void close() throws SQLException {
        if(connection!=null) try { connection.rollback(); } finally { connection.close(); }
    }
    private long number(String query) throws SQLException {
        try(ResultSet r=sql.executeQuery(query)){assertTrue(r.next());return r.getLong(1);}
    }
    private void rejects(String state,String statement) {
        assertEquals(state,assertThrows(SQLException.class,()->sql.executeUpdate(statement)).getSQLState());
    }
    private void mark() throws SQLException {
        sql.executeUpdate("INSERT INTO intake_marks(course_id,planned_at) VALUES("+course+",now())");
    }
    @Test public void createRead() throws Exception {
        assertEquals(med,number("SELECT medication_id FROM medications WHERE user_id="+user+" AND name='А'"));
    }
    @Test public void updateRead() throws Exception {
        assertEquals(1,sql.executeUpdate("UPDATE medications SET name='Б' WHERE medication_id="+med));
        assertEquals(med,number("SELECT medication_id FROM medications WHERE user_id="+user+" AND name='Б'"));
    }
    @Test public void notNullName() {
        rejects("23502","UPDATE medications SET name=NULL WHERE medication_id="+med);
    }
    @Test public void uniqueLogin() {
        rejects("23505","INSERT INTO users(login,password_hash) VALUES('"+login+"','fixture')");
    }
    @Test public void missingOwner() {
        rejects("23503","UPDATE medications SET user_id=-1 WHERE medication_id="+med);
    }
    @Test public void wrongOwner() throws Exception {
        long other=number("INSERT INTO users(login,password_hash) VALUES('"+login+"b','fixture') RETURNING user_id");
        rejects("23503","UPDATE medication_courses SET user_id="+other+" WHERE course_id="+course);
    }
    @Test public void courseCascade() throws Exception {
        mark();
        sql.executeUpdate("DELETE FROM medication_courses WHERE course_id="+course);
        assertEquals(0,number("SELECT count(*) FROM intake_marks WHERE course_id="+course));
        assertEquals(1,number("SELECT count(*) FROM medications WHERE medication_id="+med));
    }
    @Test public void userCascade() throws Exception {
        mark();
        sql.executeUpdate("INSERT INTO doctor_visits(user_id,visit_datetime,specialist) VALUES("+user+",now(),'Врач')");
        sql.executeUpdate("DELETE FROM users WHERE user_id="+user);
        for(String table:new String[]{"medications","medication_courses","doctor_visits"})
            assertEquals(0,number("SELECT count(*) FROM "+table+" WHERE user_id="+user));
        assertEquals(0,number("SELECT count(*) FROM intake_marks WHERE course_id="+course));
    }
    @Test public void badDose() { rejects("23514","UPDATE medication_courses SET dosage=-1 WHERE course_id="+course); }
    @Test public void badFrequency() { rejects("23514","UPDATE medication_courses SET periodicity='interval',interval_days=0 WHERE course_id="+course); }
    @Test public void badStatus() { rejects("23514","INSERT INTO intake_marks(course_id,planned_at,status) VALUES("+course+",now(),'other')"); }
    @Test public void uniqueTime() throws Exception {
        mark();
        rejects("23505","INSERT INTO intake_marks(course_id,planned_at) VALUES("+course+",now())");
    }
}
