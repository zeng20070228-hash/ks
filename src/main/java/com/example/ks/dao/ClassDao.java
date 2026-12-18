package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 班级数据访问。
 * 列表顺带统计每个班级的排课数 —— 列表要显示，删除前也要用它做引用检查。
 */
@Repository
public class ClassDao {

    private final Db db;

    public ClassDao(Db db) {
        this.db = db;
    }

    /** 列表查询，keyword 匹配班级号/班级名/专业，grade 精确匹配年级 */
    public List<Map<String, Object>> search(String keyword, String grade) {
        StringBuilder sql = new StringBuilder(
                "SELECT c.class_id, c.class_no, c.name, c.major, c.grade, c.student_count, " +
                "(SELECT COUNT(*) FROM schedule s WHERE s.class_id = c.class_id) AS schedule_cnt " +
                "FROM class_info c WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (c.class_no LIKE ? OR c.name LIKE ? OR c.major LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (grade != null && !grade.isBlank()) {
            sql.append(" AND c.grade = ?");
            args.add(grade);
        }
        sql.append(" ORDER BY c.grade DESC, c.class_no");

        return db.query(sql.toString(), args.toArray());
    }

    /** 年级下拉选项：从已有数据里取，避免写死 */
    public List<Map<String, Object>> optionGrades() {
        return db.query("SELECT DISTINCT grade FROM class_info " +
                "WHERE grade IS NOT NULL AND grade <> '' ORDER BY grade DESC");
    }

    public Map<String, Object> findById(int classId) {
        return db.queryOne(
                "SELECT class_id, class_no, name, major, grade, student_count " +
                "FROM class_info WHERE class_id = ?", classId);
    }

    /** 班级号唯一性校验；excludeId 用于编辑时排除自己 */
    public boolean classNoExists(String classNo, Integer excludeId) {
        if (excludeId == null) {
            return db.queryLong("SELECT COUNT(*) FROM class_info WHERE class_no = ?", classNo) > 0;
        }
        return db.queryLong("SELECT COUNT(*) FROM class_info WHERE class_no = ? AND class_id <> ?",
                classNo, excludeId) > 0;
    }

    public void insert(String classNo, String name, String major, String grade, Integer studentCount) {
        db.update("INSERT INTO class_info(class_no, name, major, grade, student_count) " +
                  "VALUES (?,?,?,?,?)",
                classNo, name, major, grade, studentCount);
    }

    public int update(int classId, String classNo, String name, String major, String grade,
                       Integer studentCount) {
        return db.update("UPDATE class_info SET class_no = ?, name = ?, major = ?, grade = ?, " +
                  "student_count = ? WHERE class_id = ?",
                classNo, name, major, grade, studentCount, classId);
    }

    public long countSchedules(int classId) {
        return db.queryLong("SELECT COUNT(*) FROM schedule WHERE class_id = ?", classId);
    }

    /** 级联删除班级：同一事务里先删该班级的排课记录，再删班级本人 */
    public void deleteCascade(int classId) {
        db.tx(c -> {
            db.update(c, "DELETE FROM schedule WHERE class_id = ?", classId);
            db.update(c, "DELETE FROM class_info WHERE class_id = ?", classId);
        });
    }
}
