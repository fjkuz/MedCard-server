package ru.practice.server;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

/** Персональная медицинская карта. Владелец всегда определяется по сессии. */
@RestController
@RequestMapping("/records")
class RecordsController {
    private final AuthController auth;
    private final JdbcTemplate db;
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");

    private final CourseService courses;
    RecordsController(AuthController auth, JdbcTemplate db, CourseService courses) {
        this.courses=courses;
        this.auth = auth;
        this.db = db;
    }

    record Change(String action, Long id, String name, String type, String description,
                  String specialist, String institution, String reason, String diagnosis,
                  String note, LocalDateTime time, BigDecimal dose, String unit, String status, Long visitId,
                  Long medicine, LocalDate start, LocalDate end, String times, String frequency,
                  Integer gap, String weekdays, String duration, Integer days, BigDecimal stock,LocalDate focus) {}

    @GetMapping
    @Transactional
    Map<String,Object> load(@RequestHeader(value="Authorization",required=false) String header,
                            @RequestParam(required=false,name="focus") LocalDate focus) {
        long user=auth.me(header).id();
        db.queryForObject("SELECT user_id FROM users WHERE user_id=? FOR UPDATE",Long.class,user);
        courses.sync(user,focus);
        return records(user);
    }

    @PostMapping
    @Transactional
    Map<String,Object> save(@RequestHeader(value="Authorization",required=false) String header,
                            @RequestBody Change c) {
        long user = auth.me(header).id();
        db.queryForObject("SELECT user_id FROM users WHERE user_id=? FOR UPDATE",Long.class,user);
        if (c.action == null) throw new ResponseStatusException(BAD_REQUEST);
        Long id = switch (c.action) {
            case "course" -> courses.change(user,c,c.medicine==null?medicine(user,c):c.medicine);
            case "finishCourse","deleteCourse" -> courses.change(user,c,null);
            case "courseLink" -> {
                courses.checkVisit(user,c.visitId);
                changed(db.update("""
                    UPDATE medication_courses SET visit_id=?,instructions=?,prescribed_at=? WHERE course_id=? AND user_id=?
                    """,c.visitId,c.visitId==null?null:field(c.note,2000,false),c.visitId==null?null:LocalDate.now(MOSCOW),c.id,user));
                yield c.id;
            }
            case "medicine" -> medicine(user,c);
            case "snooze" -> {
                changed(db.update("""
                    UPDATE intake_marks i SET postponed_until=date_trunc('second',now())+interval '15 minutes'
                    FROM medication_courses c WHERE c.course_id=i.course_id AND c.user_id=? AND i.intake_id=?
                      AND i.planned_at<=now() AND i.status IS NULL
                    """,user,c.id));
                yield c.id;
            }
            case "link" -> {
                if(c.visitId!=null && !Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM doctor_visits WHERE visit_id=? AND user_id=?)",Boolean.class,c.visitId,user)))
                    throw new ResponseStatusException(NOT_FOUND);
                changed(db.update("""
                    UPDATE medication_courses c SET visit_id=?,instructions=?,prescribed_at=?
                    FROM intake_marks i WHERE i.course_id=c.course_id AND i.intake_id=? AND c.user_id=?
                    """,c.visitId,c.visitId==null?null:field(c.note,2000,false),
                    c.visitId==null?null:LocalDate.now(MOSCOW),c.id,user));
                yield c.id;
            }
            case "move" -> {
                OffsetDateTime target=time(c);
                if(!target.isAfter(OffsetDateTime.now())) throw new ResponseStatusException(BAD_REQUEST);
                changed(db.update("""
                    UPDATE doctor_visits SET status='moved' WHERE user_id=? AND visit_id=? AND status='planned'
                      AND visit_datetime<>?
                    """,user,c.id,target));
                yield db.queryForObject("""
                    INSERT INTO doctor_visits(user_id,visit_datetime,specialist,institution,reason,additional_info,previous_visit_id)
                    SELECT user_id,?,specialist,institution,reason,additional_info,visit_id FROM doctor_visits
                    WHERE visit_id=? AND user_id=? RETURNING visit_id
                    """,Long.class,target,c.id,user);
            }
            case "visit" -> visit(user,c);
            case "schedule" -> schedule(user,c);
            case "mark" -> mark(user,c);
            case "result" -> result(user,c);
            case "deleteMedicine","deleteVisit","cancelIntake" -> remove(user,c);
            default -> throw new ResponseStatusException(BAD_REQUEST);
        };
        courses.sync(user,c.focus);
        var data = records(user);
        data.put("saved",id);
        return data;
    }

    private Map<String,Object> records(long user) {
        Map<String,Object> data = new HashMap<>();
        data.put("courses",courses.list(user));
        data.put("meds",db.queryForList("""
            SELECT medication_id AS id,name,type,description FROM medications
            WHERE user_id=? ORDER BY lower(name),medication_id
            """,user));
        data.put("visits",db.queryForList("""
            SELECT visit_id AS id,previous_visit_id AS previous,specialist,institution,reason,diagnosis,additional_info AS note,status,
             to_char(visit_datetime AT TIME ZONE 'Europe/Moscow','YYYY-MM-DD"T"HH24:MI') AS time
            FROM doctor_visits WHERE user_id=? ORDER BY visit_datetime
            """,user));
        data.put("intakes",db.queryForList("""
            SELECT i.intake_id AS id,c.course_id AS course,c.medication_id AS medicine,m.name,c.visit_id AS visit,c.instructions,coalesce(i.planned_dose,c.dosage) AS dose,coalesce(i.planned_unit,c.dosage_unit) AS unit,
             to_char(i.planned_at AT TIME ZONE 'Europe/Moscow','YYYY-MM-DD"T"HH24:MI') AS time,
             (i.reviewed_at IS NOT NULL) AS reviewed,
             coalesce(i.status,CASE WHEN now()>=i.planned_at+interval '15 minutes' THEN 'missed' ELSE 'planned' END) AS status,
             to_char(i.postponed_until AT TIME ZONE 'Europe/Moscow','YYYY-MM-DD"T"HH24:MI:SS') AS postponed
            FROM intake_marks i JOIN medication_courses c USING(course_id)
            JOIN medications m ON m.medication_id=c.medication_id AND m.user_id=c.user_id
            WHERE c.user_id=? ORDER BY i.planned_at
            """,user));
        return data;
    }

    private String field(String s,int limit,boolean required) {
        String value = s == null ? "" : s.strip();
        if (value.length()>limit || (required && value.isEmpty()) || value.indexOf(0)>=0)
            throw new ResponseStatusException(BAD_REQUEST);
        return value;
    }

    private void changed(int rows) {
        if (rows!=1) throw new ResponseStatusException(NOT_FOUND);
    }

    private OffsetDateTime time(Change c) {
        if (c.time==null || c.time.getYear()<1900 || c.time.getYear()>2200)
            throw new ResponseStatusException(BAD_REQUEST);
        return c.time.withSecond(0).withNano(0).atZone(MOSCOW).toOffsetDateTime();
    }

    private Long medicine(long user,Change c) {
        String name=field(c.name,100,true), type=field(c.type,30,true), desc=field(c.description,2000,false);
        if (c.id==null || "course".equals(c.action)) return db.queryForObject("""
            INSERT INTO medications(user_id,name,type,description) VALUES(?,?,?,?) RETURNING medication_id
            """,Long.class,user,name,type,desc);
        courses.checkType(user,c.id,type);
        changed(db.update("UPDATE medications SET name=?,type=?,description=? WHERE medication_id=? AND user_id=?",
                name,type,desc,c.id,user));
        return c.id;
    }

    private Long visit(long user,Change c) {
        String doctor=field(c.specialist,100,true), clinic=field(c.institution,150,false);
        String reason=field(c.reason,1000,false), diagnosis=field(c.diagnosis,1000,false), note=field(c.note,2000,false);
        OffsetDateTime date=time(c);
        if (c.id==null) return db.queryForObject("""
            INSERT INTO doctor_visits(user_id,visit_datetime,specialist,institution,reason,diagnosis,additional_info)
            VALUES(?,?,?,?,?,?,?) RETURNING visit_id
            """,Long.class,user,date,doctor,clinic,reason,diagnosis,note);
        changed(db.update("""
            UPDATE doctor_visits SET visit_datetime=?,specialist=?,institution=?,reason=?,diagnosis=?,additional_info=?,
             status=CASE WHEN visit_datetime<>? THEN 'planned' ELSE status END
            WHERE visit_id=? AND user_id=? AND status<>'moved'
            """,date,doctor,clinic,reason,diagnosis,note,date,c.id,user));
        return c.id;
    }

    // Разовый приём — однодневный курс с одним временем.
    private Long schedule(long user,Change c) {
        OffsetDateTime date=time(c);
        if (c.dose==null || c.dose.signum()<=0 || c.dose.scale()>2 ||
                c.dose.compareTo(new BigDecimal("99999999.99"))>0) throw new ResponseStatusException(BAD_REQUEST);
        this.courses.checkMedicine(user,c.id,c.unit);
        var courses=db.queryForList("""
            INSERT INTO medication_courses(user_id,medication_id,dosage,dosage_unit,intake_times,start_date,
                periodicity,duration_type,duration_days,end_date)
            SELECT user_id,medication_id,?,?,ARRAY[?::time],?,'daily','days',1,?
            FROM medications WHERE medication_id=? AND user_id=? RETURNING course_id
            """,Long.class,c.dose,field(c.unit,20,true),date.toLocalTime(),date.toLocalDate(),date.toLocalDate(),c.id,user);
        changed(courses.size());
        return db.queryForObject("INSERT INTO intake_marks(course_id,planned_at) VALUES(?,?) RETURNING intake_id",
                Long.class,courses.get(0),date);
    }

    private Long mark(long user,Change c) {
        if("taken".equals(c.status))courses.checkStock(user,c.id);
        if (!"taken".equals(c.status) && !"missed".equals(c.status)) throw new ResponseStatusException(BAD_REQUEST);
        changed(db.update("""
            UPDATE intake_marks i SET status=?,postponed_until=NULL,actual_at=CASE WHEN ?='taken' THEN now() END,reviewed_at=now()
            FROM medication_courses c WHERE i.course_id=c.course_id AND c.user_id=? AND i.intake_id=?
              AND i.planned_at<=now()
            """,c.status,c.status,user,c.id));
        return c.id;
    }

    private Long result(long user,Change c) {
        if (!"attended".equals(c.status) && !"missed".equals(c.status)) throw new ResponseStatusException(BAD_REQUEST);
        changed(db.update("""
            UPDATE doctor_visits SET status=? WHERE user_id=? AND visit_id=? AND status<>'moved' AND visit_datetime<=now()
            """,c.status,user,c.id));
        return c.id;
    }

    private Long remove(long user,Change c) {
        if ("deleteMedicine".equals(c.action)) {
            if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM medication_courses WHERE user_id=? AND medication_id=?)
                """,Boolean.class,user,c.id))) throw new ResponseStatusException(CONFLICT);
            changed(db.update("DELETE FROM medications WHERE medication_id=? AND user_id=?",c.id,user));
        } else if ("deleteVisit".equals(c.action)) {
            db.update("UPDATE medication_courses SET instructions=NULL,prescribed_at=NULL WHERE user_id=? AND visit_id=?",user,c.id);
            changed(db.update("DELETE FROM doctor_visits WHERE visit_id=? AND user_id=?",c.id,user));
        } else {
            changed(db.update("""
                DELETE FROM medication_courses c USING intake_marks i
                WHERE c.course_id=i.course_id AND i.intake_id=? AND c.user_id=? AND c.duration_days=1
                  AND cardinality(c.intake_times)=1 AND c.visit_id IS NULL
                  AND NOT EXISTS(SELECT 1 FROM intake_marks sibling WHERE sibling.course_id=c.course_id
                    AND sibling.intake_id<>i.intake_id)
                """,c.id,user));
        }
        return c.id;
    }
}
