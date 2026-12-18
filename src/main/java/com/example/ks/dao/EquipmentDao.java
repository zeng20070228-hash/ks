package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 设备字典数据访问。
 * 设备与教室是多对多（room_equipment），删除设备时外键 ON DELETE CASCADE
 * 会一并解除关联，所以列表里先统计每台设备被多少间教室使用，便于删除前提示。
 */
@Repository
public class EquipmentDao {

    private final Db db;

    public EquipmentDao(Db db) {
        this.db = db;
    }

    /** 列表查询，keyword 匹配设备名称 */
    public List<Map<String, Object>> search(String keyword) {
        StringBuilder sql = new StringBuilder(
                "SELECT e.equip_id, e.name, " +
                "(SELECT COUNT(*) FROM room_equipment re WHERE re.equip_id = e.equip_id) AS room_cnt " +
                "FROM equipment e WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND e.name LIKE ?");
            args.add("%" + keyword.trim() + "%");
        }
        sql.append(" ORDER BY e.equip_id");

        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int equipId) {
        return db.queryOne("SELECT equip_id, name FROM equipment WHERE equip_id = ?", equipId);
    }

    /** 设备名唯一性校验；excludeId 用于编辑时排除自己 */
    public boolean nameExists(String name, Integer excludeId) {
        if (excludeId == null) {
            return db.queryLong("SELECT COUNT(*) FROM equipment WHERE name = ?", name) > 0;
        }
        return db.queryLong("SELECT COUNT(*) FROM equipment WHERE name = ? AND equip_id <> ?",
                name, excludeId) > 0;
    }

    public void insert(String name) {
        db.update("INSERT INTO equipment(name) VALUES (?)", name);
    }

    public int update(int equipId, String name) {
        return db.update("UPDATE equipment SET name = ? WHERE equip_id = ?", name, equipId);
    }

    public long countRooms(int equipId) {
        return db.queryLong("SELECT COUNT(*) FROM room_equipment WHERE equip_id = ?", equipId);
    }

    /** 删除设备；room_equipment 的关联行由外键 ON DELETE CASCADE 自动清除 */
    public void delete(int equipId) {
        db.update("DELETE FROM equipment WHERE equip_id = ?", equipId);
    }
}
