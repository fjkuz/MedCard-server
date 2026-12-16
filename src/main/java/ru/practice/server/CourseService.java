package ru.practice.server;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import static ru.practice.server.RecordsController.Change;

@Service
final class CourseService {
    private final JdbcTemplate db;
    private static final ZoneId ZONE=ZoneId.of("Europe/Moscow");
    CourseService(JdbcTemplate db){this.db=db;}

    private static void require(boolean ok){
        if(!ok) throw new ResponseStatusException(BAD_REQUEST);
    }
    private static void found(boolean ok){
        if(!ok) throw new ResponseStatusException(NOT_FOUND);
    }
    private static boolean quantity(BigDecimal n){
        return n!=null && n.scale()<=2 && n.signum()>0 && n.compareTo(new BigDecimal("99999999.99"))<=0;
    }
    static boolean compatible(String type,String unit){
        if(unit==null)return false;
        return (switch(type){
            case "Таблетки","Капсулы" -> Set.of("шт.","мг","г");
            case "Инъекции","Жидкие средства" -> Set.of("мл","мг");
            case "Процедуры" -> Set.of("процедура");
            case "Капли" -> Set.of("кап.","мл");
            case "Мази","Кремы","Гели" -> Set.of("г","мг");
            case "Спреи" -> Set.of("доза");
            default -> Set.of("шт.","мг","г","мл","кап.","доза","процедура");
        }).contains(unit);
    }
    void checkType(long user,long med,String type){
        for(String u:db.queryForList("SELECT DISTINCT dosage_unit FROM medication_courses WHERE user_id=? AND medication_id=?",String.class,user,med))
            if(!compatible(type,u))throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
    }
    void checkMedicine(long user,Long med,String unit){
        var types=db.queryForList("SELECT type FROM medications WHERE user_id=? AND medication_id=?",String.class,user,med);
        found(!types.isEmpty());
        require(compatible(types.get(0),unit));
    }
    void checkStock(long user,Long intake){
        require(!db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM intake_marks i JOIN medication_courses c USING(course_id)
              WHERE c.user_id=? AND i.intake_id=? AND c.stock_quantity IS NOT NULL AND (
                coalesce(i.planned_unit,c.dosage_unit)<>c.dosage_unit OR
                coalesce(i.planned_dose,c.dosage)+coalesce((SELECT sum(coalesce(m.planned_dose,c.dosage))
                  FROM intake_marks m WHERE m.course_id=c.course_id AND m.status='taken' AND m.intake_id<>i.intake_id),0)>c.stock_quantity))
            """,Boolean.class,user,intake));
    }
    void checkVisit(long user,Long id){
        if(id!=null)found(db.queryForObject("SELECT EXISTS(SELECT 1 FROM doctor_visits WHERE user_id=? AND visit_id=?)",Boolean.class,user,id));
    }

    Long change(long user,Change c,Long med){
        if("deleteCourse".equals(c.action())){
            found(db.update("DELETE FROM medication_courses WHERE user_id=? AND course_id=?",user,c.id())==1);
            return c.id();
        }
        if("finishCourse".equals(c.action())){
            found(db.update("UPDATE medication_courses SET finished_at=now(),status='completed' WHERE user_id=? AND course_id=?",user,c.id())==1);
            removeFuture(c.id());
            return c.id();
        }
        checkMedicine(user,med,c.unit());
        checkVisit(user,c.visitId());
        require(quantity(c.dose()) && c.start()!=null && c.start().getYear()>=1900 && c.start().getYear()<=2200);
        require(c.times()!=null && c.times().matches("([01][0-9]|2[0-3]):[0-5][0-9](,([01][0-9]|2[0-3]):[0-5][0-9]){0,23}"));
        String[] times=c.times().split(",");
        Arrays.sort(times);
        require(new HashSet<>(Arrays.asList(times)).size()==times.length);
        String weekdays=null;
        Integer gap=null,days=null;
        LocalDate end=null;
        BigDecimal stock=null;
        require(c.frequency()!=null && c.duration()!=null);
        switch(c.frequency()){
            case "daily" -> {}
            case "interval" -> {gap=c.gap();require(gap!=null && gap>0 && gap<=36500);}
            case "weekdays" -> {
                weekdays=c.weekdays();
                require(weekdays!=null && weekdays.matches("[1-7](,[1-7]){0,6}"));
            }
            default -> throw new ResponseStatusException(BAD_REQUEST);
        }
        switch(c.duration()){
            case "date" -> {end=c.end();require(end!=null && !end.isBefore(c.start()) && end.getYear()<=2200);}
            case "days" -> {days=c.days();require(days!=null && days>0 && days<=36500);end=c.start().plusDays(days-1);}
            case "stock" -> {stock=c.stock();require(quantity(stock) && stock.compareTo(c.dose())>=0);}
            case "unlimited" -> {}
            default -> throw new ResponseStatusException(BAD_REQUEST);
        }
        if(weekdays!=null && end!=null){
            boolean any=false;
            for(int i=0;i<7 && !c.start().plusDays(i).isAfter(end);i++)
                any|=weekdays.contains(""+c.start().plusDays(i).getDayOfWeek().getValue());
            require(any);
        }
        LocalDate first=c.start();
        if(c.id()!=null){
            var old=db.queryForList("SELECT medication_id,dosage_unit FROM medication_courses WHERE user_id=? AND course_id=?",user,c.id());
            found(!old.isEmpty());
            boolean past=db.queryForObject("SELECT EXISTS(SELECT 1 FROM intake_marks WHERE course_id=? AND planned_at<=now())",Boolean.class,c.id());
            if(past) require(med.equals(old.get(0).get("medication_id")) && (stock==null || c.unit().equals(old.get(0).get("dosage_unit"))));
            if(stock!=null)require(db.queryForObject("""
                SELECT coalesce(sum(coalesce(planned_dose,c.dosage)),0)<=?
                  AND coalesce(bool_and(coalesce(planned_unit,c.dosage_unit)=?),true)
                FROM intake_marks i JOIN medication_courses c USING(course_id)
                WHERE course_id=? AND i.status='taken'
                """,Boolean.class,stock,c.unit(),c.id()));
            removeFuture(c.id());
            db.update("""
                UPDATE intake_marks i SET planned_dose=c.dosage,planned_unit=c.dosage_unit FROM medication_courses c
                WHERE i.course_id=c.course_id AND c.course_id=? AND i.planned_dose IS NULL
                """,c.id());
            db.update("""
                UPDATE medication_courses SET medication_id=?,dosage=?,dosage_unit=?,intake_times=string_to_array(?,',')::time[],
                start_date=?,periodicity=?,interval_days=?,weekdays=string_to_array(?,',')::smallint[],duration_type=?,
                end_date=?,duration_days=?,stock_quantity=?,revised_at=now(),finished_at=NULL,status='active' WHERE course_id=?
                """,med,c.dose(),c.unit(),String.join(",",times),first,c.frequency(),gap,weekdays,c.duration(),end,days,stock,c.id());
            return c.id();
        }
        require(!first.isBefore(LocalDate.now(ZONE).minusYears(2)));
        require(c.note()==null || c.note().length()<=2000);
        return db.queryForObject("""
            INSERT INTO medication_courses(user_id,medication_id,dosage,dosage_unit,intake_times,start_date,periodicity,interval_days,
            weekdays,duration_type,end_date,duration_days,stock_quantity,visit_id,instructions,prescribed_at)
            VALUES(?,?,?,?,string_to_array(?,',')::time[],?,?,?,string_to_array(?,',')::smallint[],?,?,?,?,?,?,?) RETURNING course_id
            """,Long.class,user,med,c.dose(),c.unit(),String.join(",",times),first,c.frequency(),gap,weekdays,c.duration(),end,days,stock,
            c.visitId(),c.visitId()==null?null:c.note(),c.visitId()==null?null:LocalDate.now(ZONE));
    }
    private void removeFuture(Long id){
        db.update("DELETE FROM intake_marks WHERE course_id=? AND planned_at>now()",id);
    }

    // Историю сохраняем, будущие события достраиваем на два месяца и на выбранную неделю.
    void sync(long user,LocalDate focus){
        LocalDate today=LocalDate.now(ZONE);
        if(focus==null) focus=today;
        require(focus.getYear()>=1900 && focus.getYear()<=2300);
        db.update("""
            UPDATE medication_courses c SET status=CASE WHEN finished_at IS NOT NULL OR end_date<?
              OR stock_quantity-COALESCE((SELECT sum(coalesce(planned_dose,c.dosage)) FROM intake_marks i
                 WHERE i.course_id=c.course_id AND i.status='taken'),0)<dosage THEN 'completed' ELSE 'active' END
            WHERE user_id=? AND stock_quantity IS NOT NULL
            """,today,user);
        db.update("""
            DELETE FROM intake_marks i USING medication_courses c WHERE c.user_id=? AND i.course_id=c.course_id
              AND c.status='completed' AND i.planned_at>now()
            """,user);
        db.update("""
            INSERT INTO intake_marks(course_id,planned_at,planned_dose,planned_unit)
            SELECT c.course_id,(d.day+t) AT TIME ZONE 'Europe/Moscow',c.dosage,c.dosage_unit
            FROM medication_courses c CROSS JOIN LATERAL (
                SELECT c.start_date+n AS day FROM generate_series(
                  greatest(0,coalesce((c.revised_at AT TIME ZONE 'Europe/Moscow')::date-c.start_date,0)),
                  least(coalesce(c.end_date,'infinity'::date),greatest(?::date,c.start_date)+60)-c.start_date) n
                UNION SELECT ?::date+n FROM generate_series(-6,6) n
            ) d CROSS JOIN unnest(c.intake_times) t
            WHERE c.user_id=? AND c.status='active' AND d.day>=c.start_date AND (c.end_date IS NULL OR d.day<=c.end_date)
            AND (c.revised_at IS NULL OR (d.day+t) AT TIME ZONE 'Europe/Moscow'>c.revised_at)
            AND (c.periodicity='daily' OR (c.periodicity='interval' AND (d.day-c.start_date)%c.interval_days=0)
              OR (c.periodicity='weekdays' AND extract(isodow from d.day)::int=ANY(c.weekdays)))
            ON CONFLICT(course_id,planned_at) DO NOTHING
            """,today,focus,user);
    }

    List<Map<String,Object>> list(long user){
        return db.queryForList("""
            SELECT c.course_id AS id,c.medication_id AS medicine,m.name,m.type,c.dosage AS dose,c.dosage_unit AS unit,
              c.visit_id AS visit,c.instructions,c.start_date::text AS start,c.end_date::text AS end,
              c.periodicity AS frequency,c.interval_days AS gap,array_to_string(c.weekdays,',') AS weekdays,
              c.duration_type AS duration,c.duration_days AS days,c.stock_quantity AS stock,
              array_to_string(ARRAY(SELECT to_char(t,'HH24:MI') FROM unnest(c.intake_times) t),',') AS times,
              x.taken,x.total,x.past,c.stock_quantity-x.used AS remaining,
              CASE WHEN c.status='completed' OR c.end_date<(now() AT TIME ZONE 'Europe/Moscow')::date
                OR (c.end_date<=(now() AT TIME ZONE 'Europe/Moscow')::date+60 AND x.pending=0)
                THEN 'completed' ELSE 'active' END AS status
            FROM medication_courses c JOIN medications m USING(medication_id,user_id)
            CROSS JOIN LATERAL (SELECT count(*) AS total,count(*) FILTER(WHERE planned_at<=now()) AS past,
              count(*) FILTER(WHERE status='taken') AS taken,
              count(*) FILTER(WHERE status IS NULL AND planned_at+interval '15 minutes'>now()) AS pending,
              coalesce(sum(coalesce(planned_dose,c.dosage)) FILTER(WHERE status='taken'),0) AS used
              FROM intake_marks WHERE course_id=c.course_id) x
            WHERE c.user_id=? ORDER BY c.start_date DESC,c.course_id DESC
            """,user);
    }
}
