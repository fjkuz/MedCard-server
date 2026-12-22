package ru.practice.server;

import org.junit.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.Assert.*;
import static ru.practice.server.CourseService.compatible;

/** Проверки без Spring-контекста, сети и СУБД. */
public class RulesTest {
    private static void invalid(String login, String pass) {
        var input = new AuthController.Credentials(login, pass, null);
        assertEquals(400, assertThrows(ResponseStatusException.class, input::validate)
                .getStatusCode().value());
    }

    @Test public void lowerBounds() { new AuthController.Credentials("abc","a".repeat(8),null).validate(); }
    @Test public void upperBounds() { new AuthController.Credentials("z".repeat(50),"0".repeat(50),null).validate(); }
    @Test public void shortLogin() { invalid("ab","password"); }
    @Test public void longLogin() { invalid("a".repeat(51),"password"); }
    @Test public void uppercase() { invalid("Alice","password"); }
    @Test public void digit() { invalid("alice1","password"); }
    @Test public void space() { invalid("al ice","password"); }
    @Test public void cyrillic() { invalid("алиса","password"); }
    @Test public void missingLogin() { invalid(null,"password"); }
    @Test public void shortPassword() { invalid("alice","a".repeat(7)); }
    @Test public void longPassword() { invalid("alice","a".repeat(51)); }
    @Test public void blankPassword() { invalid("alice"," ".repeat(8)); }
    @Test public void missingPassword() { invalid("alice",null); }
    @Test public void tabletCount() { assertTrue(compatible("Таблетки","шт.")); }
    @Test public void capsuleVolume() { assertFalse(compatible("Капсулы","мл")); }
    @Test public void dropsVolume() { assertTrue(compatible("Капли","мл")); }
    @Test public void sprayDose() { assertTrue(compatible("Спреи","доза")); }
    @Test public void missingUnit() { assertFalse(compatible("Процедуры",null)); }
    @Test public void gelMass() { assertTrue(compatible("Гели","мг")); }
    @Test public void injectionCount() { assertFalse(compatible("Инъекции","шт.")); }
}
