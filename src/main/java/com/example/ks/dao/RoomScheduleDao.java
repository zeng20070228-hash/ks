package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * 教室安排数据访问：空闲教室查询（调用 sp_free_rooms）与单间教室的周课表。
 * <p>
 * 排课按「周次区间 + 单双周」占用，借用以「具体日期」占用；
 * 周课表只按教学周判断排课占用，借用记录统一在「借用管理」里看。
 */
@Repository
public class RoomScheduleDao {

    private final Db db;

    public RoomScheduleDao(Db db) {
        this.db = db;
    }

    // ---------------- 空闲教室查询（列表模式） ----------------

    /**
     * 调用 sp_free_rooms 查询某时段空闲的教室。
     *
     * @param day         星期（1=周一 … 5=周五）
     * @param section     第几大节（1~5）
     * @param startWeek   起始周
     * @param endWeek     结束周
     * @param weekType    单双周：全 / 单 / 双
     * @param minCapacity 容量下限
     * @return 每行含 room_id、room_no、building、floor、capacity、room_type、equipments
     */
    public List<Map<String, Object>> freeRooms(int day, int section, int startWeek, int endWeek,
                                               String weekType, int minCapacity) {
        return db.callQuery("{CALL sp_free_rooms(?,?,?,?,?,?)}",
                day, section, startWeek, endWeek, weekType, minCapacity);
    }

    /** 某个星期 + 大节对应的具体起止时间，作为结果表里的“空闲开始/结束时间” */
    public Map<String, Object> slotTime(int day, int section) {
        return db.queryOne(
                "SELECT TIME_FORMAT(start_time,'%H:%i') AS start_hm, " +
                "TIME_FORMAT(end_time,'%H:%i') AS end_hm " +
                "FROM time_slot WHERE day_of_week = ? AND section_no = ?", day, section);
    }

    /** 大节下拉选项：以周一的时段为模板，5 个工作日的时间一致 */
    public List<Map<String, Object>> sectionOptions() {
        return db.query(
                "SELECT section_no, TIME_FORMAT(start_time,'%H:%i') AS start_hm, " +
                "TIME_FORMAT(end_time,'%H:%i') AS end_hm " +
                "FROM time_slot WHERE day_of_week = 1 ORDER BY section_no");
    }

    // ---------------- 单间教室周课表（单间模式） ----------------

    /** 教室基本信息 + 设备清单 */
    public Map<String, Object> findRoom(int roomId) {
        return db.queryOne(
                "SELECT r.room_id, r.room_no, r.building, r.floor, r.capacity, r.room_type, r.status, " +
                "(SELECT GROUP_CONCAT(e.name ORDER BY e.equip_id SEPARATOR '、') " +
                "   FROM room_equipment re JOIN equipment e ON e.equip_id = re.equip_id " +
                "  WHERE re.room_id = r.room_id) AS equipments " +
                "FROM room r WHERE r.room_id = ?", roomId);
    }

    /** 全部时间段（5 天 × 5 大节），带起止时间，用来铺课表网格 */
    public List<Map<String, Object>> slots() {
        return db.query(
                "SELECT slot_id, day_of_week, section_no, " +
                "TIME_FORMAT(start_time,'%H:%i') AS start_hm, " +
                "TIME_FORMAT(end_time,'%H:%i') AS end_hm " +
                "FROM time_slot ORDER BY day_of_week, section_no");
    }

    /**
     * 某间教室在某一教学周生效的排课。
     * 命中条件：start_week <= week <= end_week，且周次类型为「全」或与本周单双一致。
     *
     * @param weekType 本周单双："单" 或 "双"
     */
    public List<Map<String, Object>> weekSchedules(int roomId, int week, String weekType) {
        return db.query(
                "SELECT s.slot_id, s.start_week, s.end_week, s.week_type, " +
                "c.course_no, c.name AS course_name, " +
                "tc.name AS teacher_name, tc.title AS teacher_title, " +
                "cl.name AS class_name " +
                "FROM schedule s " +
                "JOIN course c      ON c.course_id  = s.course_id " +
                "JOIN teacher tc    ON tc.teacher_id = s.teacher_id " +
                "JOIN class_info cl ON cl.class_id  = s.class_id " +
                "WHERE s.room_id = ? AND s.start_week <= ? AND s.end_week >= ? " +
                "  AND (s.week_type = '全' OR s.week_type = ?)", roomId, week, week, weekType);
    }
}
