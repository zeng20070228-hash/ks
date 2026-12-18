package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 课程数据访问。
 * 列表顺带统计每门课程的排课数 —— 列表要显示，删除前也要用它做引用检查。
 */
@Repository
public class CourseDao {

    private final Db db;

    public CourseDao(Db db) {
        this.db = db;
    }

    /** 列表查询，keyword 匹配课程号或课程名，courseType 精确匹配必修/选修 */
    public List<Map<String, Object>> search(String keyword, String courseType) {
        StringBuilder sql = new StringBuilder(
                "SELECT c.course_id, c.course_no, c.name, c.credit, c.hours, c.course_type, " +
                "c.need_equipment, " +
                "(SELECT COUNT(*) FROM schedule s WHERE s.course_id = c.course_id) AS schedule_cnt " +
                "FROM course c WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (c.course_no LIKE ? OR c.name LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
        }
        if (courseType != null && !courseType.isBlank()) {
            sql.append(" AND c.course_type = ?");
            args.add(courseType);
        }
        sql.append(" ORDER BY c.course_no");

        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int courseId) {
        return db.queryOne(
                "SELECT course_id, course_no, name, credit, hours, course_type, need_equipment " +
                "FROM course WHERE course_id = ?", courseId);
    }

    /** 课程号唯一性校验；excludeId 用于编辑时排除自己 */
    public boolean courseNoExists(String courseNo, Integer excludeId) {
        if (excludeId == null) {
            return db.queryLong("SELECT COUNT(*) FROM course WHERE course_no = ?", courseNo) > 0;
        }
        return db.queryLong("SELECT COUNT(*) FROM course WHERE course_no = ? AND course_id <> ?",
                courseNo, excludeId) > 0;
    }

    public void insert(String courseNo, String name, BigDecimal credit, Integer hours,
                       String courseType, String needEquipment) {
        db.update("INSERT INTO course(course_no, name, credit, hours, course_type, need_equipment) " +
                  "VALUES (?,?,?,?,?,?)",
                courseNo, name, credit, hours, courseType, needEquipment);
    }

    public int update(int courseId, String courseNo, String name, BigDecimal credit, Integer hours,
                       String courseType, String needEquipment) {
        return db.update("UPDATE course SET course_no = ?, name = ?, credit = ?, hours = ?, " +
                  "course_type = ?, need_equipment = ? WHERE course_id = ?",
                courseNo, name, credit, hours, courseType, needEquipment, courseId);
    }

    public long countSchedules(int courseId) {
        return db.queryLong("SELECT COUNT(*) FROM schedule WHERE course_id = ?", courseId);
    }

    /** 级联删除课程：同一事务里先删该课程的排课记录，再删课程本人 */
    public void deleteCascade(int courseId) {
        db.tx(c -> {
            db.update(c, "DELETE FROM schedule WHERE course_id = ?", courseId);
            db.update(c, "DELETE FROM course WHERE course_id = ?", courseId);
        });
    }
}
