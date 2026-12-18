package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 教室预约（借用）数据访问。
 * <p>
 * 预约语义：提交申请为「待审批」，不占用时段；管理员批准后写入 room_lock 锁定
 * 「教室 + 日期 + 大节」，此时其他人才不能再约。已被锁定时新申请进入 borrow_waitlist
 * 候补队列，锁定释放（取消已批准预约）后由存储过程按排队顺序把第 1 位候补转为待审批。
 * <p>
 * 审批/取消/递补都由数据库过程（sp_audit_borrow / sp_cancel_borrow / sp_promote_waitlist）
 * 与触发器 trg_borrow_before_update、room_lock 唯一键在数据库层保证一致性。
 */
@Repository
public class BorrowDao {

    private final Db db;

    public BorrowDao(Db db) {
        this.db = db;
    }

    private static final String BASE_SELECT =
            "SELECT b.borrow_id, b.room_id, b.slot_id, b.teacher_id, " +
            "DATE_FORMAT(b.borrow_date, '%Y-%m-%d') AS borrow_date, " +
            "b.purpose, b.status, b.approver, " +
            "DATE_FORMAT(b.apply_time, '%Y-%m-%d %H:%i') AS apply_time, " +
            "r.room_no, r.building, tc.name AS teacher_name, " +
            "CONCAT('周', ELT(t.day_of_week,'一','二','三','四','五','六','日'), " +
            "' 第', t.section_no, ' 大节 ', TIME_FORMAT(t.start_time,'%H:%i'), '-', " +
            "TIME_FORMAT(t.end_time,'%H:%i')) AS slot_label, " +
            "t.day_of_week, t.section_no, " +
            "EXISTS (SELECT 1 FROM room_lock rl WHERE rl.borrow_id = b.borrow_id) AS is_locked " +
            "FROM borrow b " +
            "JOIN room r      ON r.room_id     = b.room_id " +
            "JOIN teacher tc  ON tc.teacher_id = b.teacher_id " +
            "JOIN time_slot t ON t.slot_id     = b.slot_id ";

    private static final String WAIT_SELECT =
            "SELECT w.wait_id, w.room_id, w.slot_id, w.teacher_id, " +
            "DATE_FORMAT(w.borrow_date, '%Y-%m-%d') AS borrow_date, " +
            "w.purpose, w.status, w.borrow_id AS promoted_borrow_id, " +
            "DATE_FORMAT(w.queue_time, '%Y-%m-%d %H:%i') AS queue_time, " +
            "DATE_FORMAT(w.promoted_at, '%Y-%m-%d %H:%i') AS promoted_at, " +
            "r.room_no, r.building, tc.name AS teacher_name, " +
            "CONCAT('周', ELT(t.day_of_week,'一','二','三','四','五','六','日'), " +
            "' 第', t.section_no, ' 大节 ', TIME_FORMAT(t.start_time,'%H:%i'), '-', " +
            "TIME_FORMAT(t.end_time,'%H:%i')) AS slot_label, " +
            "(SELECT COUNT(*) FROM borrow_waitlist w2 " +
            "  WHERE w2.room_id = w.room_id AND w2.slot_id = w.slot_id " +
            "    AND w2.borrow_date = w.borrow_date AND w2.status = '候补中' " +
            "    AND (w2.queue_time < w.queue_time " +
            "         OR (w2.queue_time = w.queue_time AND w2.wait_id <= w.wait_id))) AS queue_pos " +
            "FROM borrow_waitlist w " +
            "JOIN room r      ON r.room_id     = w.room_id " +
            "JOIN teacher tc  ON tc.teacher_id = w.teacher_id " +
            "JOIN time_slot t ON t.slot_id     = w.slot_id ";

    // ---------------- 查 ----------------

    /** 列表：可按状态、申请教师筛选；待审批排在最前，其次按预约日期倒序 */
    public List<Map<String, Object>> search(String status, Integer teacherId) {
        StringBuilder sql = new StringBuilder(BASE_SELECT).append("WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND b.status = ?");
            args.add(status.trim());
        }
        if (teacherId != null) {
            sql.append(" AND b.teacher_id = ?");
            args.add(teacherId);
        }
        sql.append(" ORDER BY FIELD(b.status,'待审批','已批准','已驳回','已取消'), " +
                   "b.borrow_date DESC, t.section_no");
        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int borrowId) {
        return db.queryOne(BASE_SELECT + "WHERE b.borrow_id = ?", borrowId);
    }

    /** 某教室某时段被排课占用的次数（不看周次：预约按具体日期，只要有排课即视为占用） */
    public boolean scheduleOccupied(int roomId, int slotId) {
        return db.queryLong("SELECT COUNT(*) FROM schedule WHERE room_id = ? AND slot_id = ?",
                roomId, slotId) > 0;
    }

    /** 该教室该日期该大节是否已被「已批准」的预约锁定 */
    public boolean isLocked(int roomId, int slotId, String borrowDate) {
        return db.queryLong("SELECT COUNT(*) FROM room_lock " +
                        "WHERE room_id = ? AND slot_id = ? AND lock_date = ?",
                roomId, slotId, borrowDate) > 0;
    }

    /** 同一教师是否已有该时段的待审批申请（避免重复提交；不同教师可同时待审批，批准时才竞争锁定） */
    public boolean duplicatePendingExists(int roomId, int slotId, String borrowDate, int teacherId) {
        return db.queryLong("SELECT COUNT(*) FROM borrow WHERE room_id = ? AND slot_id = ? " +
                        "AND borrow_date = ? AND teacher_id = ? AND status = '待审批'",
                roomId, slotId, borrowDate, teacherId) > 0;
    }

    /** 同一教师是否已在该时段的候补队列中 */
    public boolean waitlistActiveExists(int roomId, int slotId, String borrowDate, int teacherId) {
        return db.queryLong("SELECT COUNT(*) FROM borrow_waitlist WHERE room_id = ? AND slot_id = ? " +
                        "AND borrow_date = ? AND teacher_id = ? AND status = '候补中'",
                roomId, slotId, borrowDate, teacherId) > 0;
    }

    /** 候补队列（全部，候补中排最前，同队列按排队时间与 wait_id 先到先得） */
    public List<Map<String, Object>> waitlist() {
        return db.query(WAIT_SELECT +
                "ORDER BY FIELD(w.status,'候补中','已转正','已取消'), " +
                "w.borrow_date DESC, w.queue_time, w.wait_id");
    }

    /** 按星期 + 大节找时间段（预约以"日期 + 大节"表达，落库时要换成 slot_id） */
    public Map<String, Object> slotOf(int dayOfWeek, int sectionNo) {
        return db.queryOne("SELECT slot_id, TIME_FORMAT(start_time,'%H:%i') AS start_hm, " +
                        "TIME_FORMAT(end_time,'%H:%i') AS end_hm " +
                        "FROM time_slot WHERE day_of_week = ? AND section_no = ?",
                dayOfWeek, sectionNo);
    }

    public Map<String, Object> roomBasic(int roomId) {
        return db.queryOne("SELECT room_id, room_no, building, capacity, status FROM room WHERE room_id = ?",
                roomId);
    }

    // ---------------- 下拉选项 ----------------

    public List<Map<String, Object>> optionRooms() {
        return db.query("SELECT room_id, room_no, building, capacity, status FROM room " +
                "ORDER BY building, room_no");
    }

    public List<Map<String, Object>> optionTeachers() {
        return db.query("SELECT teacher_id, teacher_no, name, title FROM teacher ORDER BY teacher_no");
    }

    public List<Map<String, Object>> optionSections() {
        return db.query("SELECT section_no, TIME_FORMAT(start_time,'%H:%i') AS start_hm, " +
                "TIME_FORMAT(end_time,'%H:%i') AS end_hm " +
                "FROM time_slot WHERE day_of_week = 1 ORDER BY section_no");
    }

    // ---------------- 写 ----------------

    /** 提交预约申请：状态为待审批，此时不锁定 */
    public void insert(int roomId, int slotId, int teacherId, String borrowDate, String purpose) {
        db.update("INSERT INTO borrow(room_id, slot_id, teacher_id, borrow_date, purpose, status) " +
                  "VALUES (?,?,?,?,?, '待审批')",
                roomId, slotId, teacherId, borrowDate, purpose);
    }

    /** 登记候补：返回 wait_id */
    public int insertWaitlist(int roomId, int slotId, int teacherId, String borrowDate, String purpose) {
        return db.insertReturningKey(
                "INSERT INTO borrow_waitlist(room_id, slot_id, teacher_id, borrow_date, purpose, status) " +
                "VALUES (?,?,?,?,?, '候补中')",
                roomId, slotId, teacherId, borrowDate, purpose);
    }

    /** 候补排队位置：同教室同日同时段「候补中」里排在第几（1 开始） */
    public int waitlistPosition(int roomId, int slotId, String borrowDate, int waitId) {
        return (int) db.queryLong(
                "SELECT COUNT(*) FROM borrow_waitlist WHERE room_id = ? AND slot_id = ? " +
                "AND borrow_date = ? AND status = '候补中' AND wait_id <= ?",
                roomId, slotId, borrowDate, waitId);
    }

    /** 取消候补登记：只有「候补中」可取消，返回受影响行数 */
    public int cancelWaitlist(int waitId) {
        return db.update("UPDATE borrow_waitlist SET status = '已取消' " +
                "WHERE wait_id = ? AND status = '候补中'", waitId);
    }

    /**
     * 取消预约：由存储过程 sp_cancel_borrow 完成状态变更、释放锁定与候补递补。
     *
     * @return 存储过程返回的中文结果，如“成功：已取消并释放锁定；……”
     */
    public String cancel(int borrowId, String operator) {
        return db.callCancelBorrow(borrowId, operator);
    }
}
