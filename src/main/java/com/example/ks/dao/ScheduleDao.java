package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 排课数据访问。
 * <p>
 * 排课是"教室 × 时间段 × 课程 × 教师 × 班级"的五元联系，也是本系统里唯一需要做冲突检测的表。
 * 冲突检测的口径：同一时间段，周次区间相交，且单双周相容。
 */
@Repository
public class ScheduleDao {

    private final Db db;

    public ScheduleDao(Db db) {
        this.db = db;
    }

    /** 每个排课行都带上可读的时段标签，避免在模板里拼字符串 */
    private static final String SLOT_LABEL =
            "CONCAT('周', ELT(t.day_of_week,'一','二','三','四','五','六','日')," +
            " ' 第', t.section_no, ' 大节 ', TIME_FORMAT(t.start_time,'%H:%i'), '-'," +
            " TIME_FORMAT(t.end_time,'%H:%i'))";

    private static final String BASE_SELECT =
            "SELECT s.schedule_id, s.room_id, s.slot_id, s.course_id, s.teacher_id, s.class_id, " +
            "s.start_week, s.end_week, s.week_type, " +
            "r.room_no, r.building, r.capacity, " +
            "c.name AS course_name, c.course_no, " +
            "tc.name AS teacher_name, tc.title AS teacher_title, " +
            "cl.name AS class_name, cl.class_no, cl.student_count, " +
            SLOT_LABEL + " AS slot_label, t.day_of_week, t.section_no " +
            "FROM schedule s " +
            "JOIN room r        ON r.room_id    = s.room_id " +
            "JOIN time_slot t   ON t.slot_id    = s.slot_id " +
            "JOIN course c      ON c.course_id  = s.course_id " +
            "JOIN teacher tc    ON tc.teacher_id = s.teacher_id " +
            "JOIN class_info cl ON cl.class_id  = s.class_id ";

    // ---------------- 查 ----------------

    public List<Map<String, Object>> search(Integer roomId, Integer teacherId,
                                            Integer classId, Integer dayOfWeek) {
        StringBuilder sql = new StringBuilder(BASE_SELECT).append("WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (roomId != null) {
            sql.append(" AND s.room_id = ?");
            args.add(roomId);
        }
        if (teacherId != null) {
            sql.append(" AND s.teacher_id = ?");
            args.add(teacherId);
        }
        if (classId != null) {
            sql.append(" AND s.class_id = ?");
            args.add(classId);
        }
        if (dayOfWeek != null) {
            sql.append(" AND t.day_of_week = ?");
            args.add(dayOfWeek);
        }
        sql.append(" ORDER BY t.day_of_week, t.section_no, r.room_no");

        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int scheduleId) {
        return db.queryOne(BASE_SELECT + "WHERE s.schedule_id = ?", scheduleId);
    }

    // ---------------- 下拉选项 ----------------

    public List<Map<String, Object>> optionRooms() {
        return db.query("SELECT room_id, room_no, building, capacity, status FROM room " +
                "ORDER BY building, room_no");
    }

    public List<Map<String, Object>> optionSlots() {
        return db.query("SELECT slot_id, day_of_week, section_no, " + SLOT_LABEL + " AS label " +
                "FROM time_slot t ORDER BY day_of_week, section_no");
    }

    public List<Map<String, Object>> optionCourses() {
        return db.query("SELECT course_id, course_no, name, credit FROM course ORDER BY course_no");
    }

    public List<Map<String, Object>> optionTeachers() {
        return db.query("SELECT teacher_id, teacher_no, name, title FROM teacher ORDER BY teacher_no");
    }

    public List<Map<String, Object>> optionClasses() {
        return db.query("SELECT class_id, class_no, name, student_count FROM class_info " +
                "ORDER BY class_no");
    }

    // ---------------- 冲突检测 ----------------

    /**
     * 查与"待保存的这条排课"冲突的记录。
     *
     * @param dimCol 检测维度：room_id / teacher_id / class_id
     * @param value  该维度的取值
     * @return 冲突记录（可能多条），无冲突时为空列表
     */
    public List<Map<String, Object>> conflicts(String dimCol, int value, int slotId,
                                               int startWeek, int endWeek, String weekType,
                                               Integer excludeId) {
        StringBuilder sql = new StringBuilder(
                "SELECT s.schedule_id, r.room_no, c.name AS course_name, " +
                "tc.name AS teacher_name, cl.name AS class_name, " +
                "s.start_week, s.end_week, s.week_type, " + SLOT_LABEL + " AS slot_label " +
                "FROM schedule s " +
                "JOIN room r        ON r.room_id    = s.room_id " +
                "JOIN time_slot t   ON t.slot_id    = s.slot_id " +
                "JOIN course c      ON c.course_id  = s.course_id " +
                "JOIN teacher tc    ON tc.teacher_id = s.teacher_id " +
                "JOIN class_info cl ON cl.class_id  = s.class_id " +
                "WHERE s." + dimCol + " = ? " +
                /* 同一时间段：节次相同 */
                "AND s.slot_id = ? " +
                /* 周次区间相交：两区间不重叠的条件是 A.end < B.start 或 A.start > B.end */
                "AND s.start_week <= ? AND s.end_week >= ? " +
                /* 单双周相容：任一方为"全"即相容，同为单或同为双也相容 */
                "AND (s.week_type = '全' OR ? = '全' OR s.week_type = ?) ");

        List<Object> args = new ArrayList<>(List.of(value, slotId, endWeek, startWeek,
                weekType == null ? "全" : weekType, weekType == null ? "全" : weekType));

        if (excludeId != null) {
            sql.append(" AND s.schedule_id <> ?");
            args.add(excludeId);
        }
        sql.append(" ORDER BY s.start_week");

        return db.query(sql.toString(), args.toArray());
    }

    /** 教室的容量与状态，保存前用来做业务校验 */
    public Map<String, Object> roomBasic(int roomId) {
        return db.queryOne("SELECT room_id, room_no, capacity, status FROM room WHERE room_id = ?",
                roomId);
    }

    /** 班级人数，保存前与教室容量比对 */
    public Map<String, Object> classBasic(int classId) {
        return db.queryOne("SELECT class_id, name, student_count FROM class_info WHERE class_id = ?",
                classId);
    }

    // ---------------- 写 ----------------

    public void insert(int roomId, int slotId, int courseId, int teacherId, int classId,
                       int startWeek, int endWeek, String weekType) {
        db.update("INSERT INTO schedule(room_id, slot_id, course_id, teacher_id, class_id, " +
                  "start_week, end_week, week_type) VALUES (?,?,?,?,?,?,?,?)",
                roomId, slotId, courseId, teacherId, classId,
                startWeek, endWeek, weekType);
    }

    public void update(int scheduleId, int roomId, int slotId, int courseId, int teacherId,
                       int classId, int startWeek, int endWeek, String weekType) {
        db.update("UPDATE schedule SET room_id = ?, slot_id = ?, course_id = ?, teacher_id = ?, " +
                  "class_id = ?, start_week = ?, end_week = ?, week_type = ? WHERE schedule_id = ?",
                roomId, slotId, courseId, teacherId, classId,
                startWeek, endWeek, weekType, scheduleId);
    }

    public void delete(int scheduleId) {
        db.update("DELETE FROM schedule WHERE schedule_id = ?", scheduleId);
    }
}
