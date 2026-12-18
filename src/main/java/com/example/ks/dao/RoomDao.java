package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 教室数据访问。
 * 列表里顺带统计每间教室的排课数、借用数 —— 列表要显示，删除前也要用它做引用检查。
 */
@Repository
public class RoomDao {

    private final Db db;

    public RoomDao(Db db) {
        this.db = db;
    }

    /** 列表查询，keyword 匹配房间号或楼栋，status 精确匹配 */
    public List<Map<String, Object>> search(String keyword, String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT r.room_id, r.room_no, r.building, r.floor, r.capacity, r.room_type, r.status, " +
                "(SELECT COUNT(*) FROM schedule s WHERE s.room_id = r.room_id) AS schedule_cnt, " +
                "(SELECT COUNT(*) FROM borrow b WHERE b.room_id = r.room_id) AS borrow_cnt " +
                "FROM room r WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (r.room_no LIKE ? OR r.building LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND r.status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY r.building, r.floor, r.room_no");

        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int roomId) {
        return db.queryOne(
                "SELECT room_id, room_no, building, floor, capacity, room_type, status " +
                "FROM room WHERE room_id = ?", roomId);
    }

    /** 房间号唯一性校验；excludeId 用于编辑时排除自己 */
    public boolean roomNoExists(String roomNo, Integer excludeId) {
        if (excludeId == null) {
            return db.queryLong("SELECT COUNT(*) FROM room WHERE room_no = ?", roomNo) > 0;
        }
        return db.queryLong("SELECT COUNT(*) FROM room WHERE room_no = ? AND room_id <> ?",
                roomNo, excludeId) > 0;
    }

    public void insert(String roomNo, String building, Integer floor, int capacity,
                       String roomType, String status) {
        db.update("INSERT INTO room(room_no, building, floor, capacity, room_type, status) " +
                  "VALUES (?,?,?,?,?,?)",
                roomNo, building, floor, capacity, roomType, status);
    }

    public void update(int roomId, String roomNo, String building, Integer floor, int capacity,
                       String roomType, String status) {
        db.update("UPDATE room SET room_no = ?, building = ?, floor = ?, capacity = ?, " +
                  "room_type = ?, status = ? WHERE room_id = ?",
                roomNo, building, floor, capacity, roomType, status, roomId);
    }

    public long countSchedules(int roomId) {
        return db.queryLong("SELECT COUNT(*) FROM schedule WHERE room_id = ?", roomId);
    }

    public long countBorrows(int roomId) {
        return db.queryLong("SELECT COUNT(*) FROM borrow WHERE room_id = ?", roomId);
    }

    public long countEquipments(int roomId) {
        return db.queryLong("SELECT COUNT(*) FROM room_equipment WHERE room_id = ?", roomId);
    }

    /**
     * 级联删除教室：同一事务里先删借用记录、排课记录、设备关联（弱实体），再删教室本人。
     * 任一步失败整体回滚。
     */
    public void deleteCascade(int roomId) {
        db.tx(c -> {
            db.update(c, "DELETE FROM borrow WHERE room_id = ?", roomId);
            db.update(c, "DELETE FROM schedule WHERE room_id = ?", roomId);
            db.update(c, "DELETE FROM room_equipment WHERE room_id = ?", roomId);
            db.update(c, "DELETE FROM room WHERE room_id = ?", roomId);
        });
    }
}
