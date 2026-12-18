package com.example.ks.controller;

import com.example.ks.dao.TeacherDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教师管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * 删除采用级联：同一事务里一并删除该教师的排课记录与借用记录，再删教师本人。
 */
@Controller
@RequestMapping("/teachers")
public class TeacherController {

    /** 职称与性别用固定字典，避免录入脏数据 */
    private static final List<String> TITLES = List.of("教授", "副教授", "讲师", "助教");
    private static final List<String> GENDERS = List.of("男", "女");

    private final TeacherDao teacherDao;

    public TeacherController(TeacherDao teacherDao) {
        this.teacherDao = teacherDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) String keyword,
                       @RequestParam(required = false) String title,
                       Model model) {
        List<Map<String, Object>> teachers = teacherDao.search(keyword, title);

        model.addAttribute("teachers", teachers);
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("title", title == null ? "" : title);
        model.addAttribute("titles", TITLES);
        return "teachers";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> teacher = new LinkedHashMap<>();
        /* 所有键都要显式放进去：SpEL 对 Map 取不存在的键会抛异常，模板里的 th:if 会用到 */
        teacher.put("teacher_id", null);
        teacher.put("teacher_no", "");
        teacher.put("name", "");
        teacher.put("gender", "");
        teacher.put("title", "讲师");
        teacher.put("dept", "");
        teacher.put("phone", "");
        model.addAttribute("teacher", teacher);
        model.addAttribute("mode", "create");
        fillDict(model);
        return "teacher-form";
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> teacher = teacherDao.findById(id);
        if (teacher == null) {
            ra.addFlashAttribute("err", "教师不存在，可能已被删除");
            return "redirect:/teachers";
        }
        model.addAttribute("teacher", teacher);
        model.addAttribute("mode", "edit");
        model.addAttribute("scheduleCnt", teacherDao.countSchedules(id));
        model.addAttribute("borrowCnt", teacherDao.countBorrows(id));
        fillDict(model);
        return "teacher-form";
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer teacherId,
                       @RequestParam(required = false) String teacherNo,
                       @RequestParam(required = false) String name,
                       @RequestParam(required = false) String gender,
                       @RequestParam(required = false) String title,
                       @RequestParam(required = false) String dept,
                       @RequestParam(required = false) String phone,
                       Model model, RedirectAttributes ra) {

        teacherNo = trim(teacherNo);
        name = trim(name);
        gender = trim(gender);
        title = trim(title);
        dept = trim(dept);
        phone = trim(phone);

        String err = validate(teacherNo, name, gender, title, dept, phone, teacherId);
        if (err != null) {
            /* 校验失败：把用户刚填的值带回表单，不让他重打一遍 */
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("teacher_id", teacherId);
            form.put("teacher_no", teacherNo);
            form.put("name", name);
            form.put("gender", gender);
            form.put("title", title);
            form.put("dept", dept);
            form.put("phone", phone);

            model.addAttribute("teacher", form);
            model.addAttribute("mode", teacherId == null ? "create" : "edit");
            model.addAttribute("err", err);
            if (teacherId != null) {
                model.addAttribute("scheduleCnt", teacherDao.countSchedules(teacherId));
                model.addAttribute("borrowCnt", teacherDao.countBorrows(teacherId));
            }
            fillDict(model);
            return "teacher-form";
        }

        /* 可选字段留空时存 NULL，不存空字符串，避免「有值但为空」的脏数据 */
        String genderVal = gender.isEmpty() ? null : gender;
        String titleVal = title.isEmpty() ? null : title;
        String deptVal = dept.isEmpty() ? null : dept;
        String phoneVal = phone.isEmpty() ? null : phone;

        try {
            if (teacherId == null) {
                teacherDao.insert(teacherNo, name, genderVal, titleVal, deptVal, phoneVal);
                ra.addFlashAttribute("msg", "已新增教师 " + name + "（" + teacherNo + "）");
            } else if (teacherDao.update(teacherId, teacherNo, name, genderVal, titleVal, deptVal, phoneVal) == 0) {
                ra.addFlashAttribute("err", "教师不存在，可能已被删除");
                return "redirect:/teachers";
            } else {
                ra.addFlashAttribute("msg", "已保存教师 " + name + "（" + teacherNo + "）");
            }
        } catch (RuntimeException e) {
            /* 并发下可能撞上唯一约束，这里兜一层，别把 500 抛给用户 */
            model.addAttribute("teacher", Map.of(
                    "teacher_id", teacherId == null ? "" : teacherId,
                    "teacher_no", teacherNo, "name", name,
                    "gender", gender, "title", title,
                    "dept", dept, "phone", phone));
            model.addAttribute("mode", teacherId == null ? "create" : "edit");
            model.addAttribute("err", "保存失败：工号可能已被占用，或数据违反约束");
            fillDict(model);
            return "teacher-form";
        }
        return "redirect:/teachers";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> teacher = teacherDao.findById(id);
        if (teacher == null) {
            ra.addFlashAttribute("err", "教师不存在，可能已被删除");
            return "redirect:/teachers";
        }
        String label = teacher.get("name") + "（" + teacher.get("teacher_no") + "）";

        long scheduleCnt = teacherDao.countSchedules(id);
        long borrowCnt = teacherDao.countBorrows(id);
        try {
            teacherDao.deleteCascade(id);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "删除失败：该教师仍有其他关联数据，已回滚");
            return "redirect:/teachers";
        }
        ra.addFlashAttribute("msg", "已删除教师 " + label + cascadeSuffix(scheduleCnt, borrowCnt));
        return "redirect:/teachers";
    }

    /** 拼接级联删除提示：只列出非零的条数 */
    private static String cascadeSuffix(long scheduleCnt, long borrowCnt) {
        if (scheduleCnt == 0 && borrowCnt == 0) return "";
        StringBuilder sb = new StringBuilder("，同时删除 ");
        if (scheduleCnt > 0) sb.append(scheduleCnt).append(" 条排课记录");
        if (borrowCnt > 0) {
            if (scheduleCnt > 0) sb.append("、");
            sb.append(borrowCnt).append(" 条借用记录");
        }
        return sb.toString();
    }

    // ---------------- 内部 ----------------
    private void fillDict(Model model) {
        model.addAttribute("titles", TITLES);
        model.addAttribute("genders", GENDERS);
    }

    /** 返回错误提示，null 表示通过 */
    private String validate(String teacherNo, String name, String gender, String title,
                            String dept, String phone, Integer teacherId) {
        if (teacherNo.isEmpty()) return "教师工号不能为空";
        if (teacherNo.length() > 20) return "教师工号不能超过 20 个字符";
        if (name.isEmpty()) return "姓名不能为空";
        if (name.length() > 50) return "姓名不能超过 50 个字符";
        if (!gender.isEmpty() && !GENDERS.contains(gender)) return "性别只能是男或女";
        if (!title.isEmpty() && !TITLES.contains(title)) return "职称不在可选范围内";
        if (dept.length() > 50) return "院系不能超过 50 个字符";
        if (!phone.isEmpty() && !phone.matches("\\d{11}")) return "手机号应为 11 位数字，或留空";
        if (teacherDao.teacherNoExists(teacherNo, teacherId)) return "工号「" + teacherNo + "」已存在，请换一个";
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
