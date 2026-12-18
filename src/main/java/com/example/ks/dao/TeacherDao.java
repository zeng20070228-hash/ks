package com.example.ks.dao;

import com.example.ks.util.Db;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 教师数据访问。
 * 列表顺带统计每位教师的排课数与借用数 —— 列表要显示，删除前也要用它做引用检查。
 */
@Repository
public class TeacherDao {

    private final Db db;

    public TeacherDao(Db db) {
        this.db = db;
    }

    /** 列表查询，keyword 匹配工号/姓名/院系，title 精确匹配职称 */
    public List<Map<String, Object>> search(String keyword, String title) {
        StringBuilder sql = new StringBuilder(
                "SELECT t.teacher_id, t.teacher_no, t.name, t.gender, t.title, t.dept, t.phone, " +
                "(SELECT COUNT(*) FROM schedule s WHERE s.teacher_id = t.teacher_id) AS schedule_cnt, " +
                "(SELECT COUNT(*) FROM borrow b WHERE b.teacher_id = t.teacher_id) AS borrow_cnt " +
                "FROM teacher t WHERE 1 = 1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (t.teacher_no LIKE ? OR t.name LIKE ? OR t.dept LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (title != null && !title.isBlank()) {
            sql.append(" AND t.title = ?");
            args.add(title);
        }
        sql.append(" ORDER BY t.teacher_no");

        return db.query(sql.toString(), args.toArray());
    }

    public Map<String, Object> findById(int teacherId) {
        return db.queryOne(
                "SELECT teacher_id, teacher_no, name, gender, title, dept, phone " +
                "FROM teacher WHERE teacher_id = ?", teacherId);
    }

    /** 工号唯一性校验；excludeId 用于编辑时排除自己 */
    public boolean teacherNoExists(String teacherNo, Integer excludeId) {
        if (excludeId == null) {
            return db.queryLong("SELECT COUNT(*) FROM teacher WHERE teacher_no = ?", teacherNo) > 0;
        }
        return db.queryLong("SELECT COUNT(*) FROM teacher WHERE teacher_no = ? AND teacher_id <> ?",
                teacherNo, excludeId) > 0;
    }

    public void insert(String teacherNo, String name, String gender, String title,
                       String dept, String phone) {
        db.update("INSERT INTO teacher(teacher_no, name, gender, title, dept, phone) " +
                  "VALUES (?,?,?,?,?,?)",
                teacherNo, name, gender, title, dept, phone);
    }

    public int update(int teacherId, String teacherNo, String name, String gender,
                       String title, String dept, String phone) {
        return db.update("UPDATE teacher SET teacher_no = ?, name = ?, gender = ?, title = ?, " +
                  "dept = ?, phone = ? WHERE teacher_id = ?",
                teacherNo, name, gender, title, dept, phone, teacherId);
    }

    public long countSchedules(int teacherId) {
        return db.queryLong("SELECT COUNT(*) FROM schedule WHERE teacher_id = ?", teacherId);
    }

    public long countBorrows(int teacherId) {
        return db.queryLong("SELECT COUNT(*) FROM borrow WHERE teacher_id = ?", teacherId);
    }

    /**
     * 级联删除教师：同一事务里先删他的借用记录、排课记录，再删教师本人。
     * 任一步失败整体回滚，不会留下「排课删了、教师还在」的半截数据。
     */
    public void deleteCascade(int teacherId) {
        db.tx(c -> {
            db.update(c, "DELETE FROM borrow WHERE teacher_id = ?", teacherId);
            db.update(c, "DELETE FROM schedule WHERE teacher_id = ?", teacherId);
            db.update(c, "DELETE FROM teacher WHERE teacher_id = ?", teacherId);
        });
    }
}
