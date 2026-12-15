CREATE TABLE IF NOT EXISTS users
(
    user_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    login varchar(50) NOT NULL,
    login_key varchar(100) UNIQUE NOT NULL,
    password_hash text NOT NULL,
    zone_id text NOT NULL DEFAULT 'Europe/Moscow',
    session_hash varchar(64) UNIQUE,
    expires_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((session_hash IS NULL) = (expires_at IS NULL))
);
CREATE TABLE IF NOT EXISTS medications
(
    medication_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users ON DELETE CASCADE,
    name varchar(100) NOT NULL CHECK (btrim(name) <> ''),
    type text NOT NULL, description text,
    UNIQUE (user_id, medication_id)
);
CREATE TABLE IF NOT EXISTS doctor_visits
(
    visit_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users ON DELETE CASCADE,
    visit_datetime timestamptz NOT NULL, specialist text NOT NULL,
    institution text, reason text, diagnosis text, additional_info text,
    status text NOT NULL DEFAULT 'planned' CHECK(status IN ('planned','attended','missed','moved')),
    previous_visit_id bigint,
    UNIQUE(user_id, visit_id),
    FOREIGN KEY(user_id, previous_visit_id) REFERENCES doctor_visits(user_id,visit_id)
        ON DELETE SET NULL (previous_visit_id)
);
CREATE TABLE IF NOT EXISTS medication_courses
(
    course_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL, medication_id bigint NOT NULL,
    visit_id bigint, instructions text, prescribed_at date,
    dosage numeric(10,2) NOT NULL CHECK (dosage > 0), dosage_unit text NOT NULL,
    intake_times time[] NOT NULL CHECK (cardinality(intake_times)>0),
    start_date date NOT NULL, periodicity text NOT NULL, interval_days int, weekdays smallint[],
    duration_type text NOT NULL, end_date date, duration_days int, stock_quantity numeric(10,2),
    status text NOT NULL DEFAULT 'active' CHECK(status IN ('active','completed')),
    FOREIGN KEY(user_id, medication_id) REFERENCES medications(user_id,medication_id) ON DELETE CASCADE,
    FOREIGN KEY(user_id, visit_id) REFERENCES doctor_visits(user_id,visit_id) ON DELETE SET NULL (visit_id),
    CHECK (end_date >= start_date AND duration_days > 0 AND stock_quantity >= 0),
    CHECK (CASE periodicity WHEN 'daily' THEN true WHEN 'interval' THEN coalesce(interval_days,0)>0
        WHEN 'weekdays' THEN coalesce(cardinality(weekdays),0)>0 AND weekdays <@ ARRAY[1,2,3,4,5,6,7]::smallint[] ELSE false END),
    CHECK (CASE duration_type WHEN 'date' THEN end_date IS NOT NULL WHEN 'days' THEN duration_days IS NOT NULL
        WHEN 'stock' THEN stock_quantity IS NOT NULL WHEN 'unlimited' THEN true ELSE false END)
);
CREATE TABLE IF NOT EXISTS intake_marks
(
    intake_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    course_id bigint NOT NULL REFERENCES medication_courses ON DELETE CASCADE,
    planned_at timestamptz NOT NULL, actual_at timestamptz,
    status text CHECK(status IN ('taken','missed')),
    postponed_until timestamptz, reviewed_at timestamptz, note text,
    UNIQUE(course_id,planned_at)
);
CREATE INDEX IF NOT EXISTS marks_time ON intake_marks(status,planned_at);
CREATE INDEX IF NOT EXISTS visit_time ON doctor_visits(user_id,visit_datetime);
