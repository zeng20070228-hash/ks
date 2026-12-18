package com.example.ks.controller;

import com.example.ks.dao.ClassDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 班级管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * 删除采用级联：同一事务里一并删除该班级的排课记录，再删班级本人。
 */
@Controller
@RequestMapping("/classes")
public class ClassController {

    private final ClassDao classDao;

    public ClassController(ClassDao classDao) {
        this.classDao = classDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) String keyword,
                       @RequestParam(required = false) String grade,
                       Model model) {
        List<Map<String, Object>> classes = classDao.search(keyword, grade);

        model.addAttribute("classes", classes);
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("grade", grade == null ? "" : grade);
        model.addAttribute("grades", classDao.optionGrades());
        return "classes";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> cls = new LinkedHashMap<>();
        /* 所有键都要显式放进去：SpEL 对 Map 取不存在的键会抛异常 */
        cls.put("class_id", null);
        cls.put("class_no", "");
        cls.put("name", "");
        cls.put("major", "");
        cls.put("grade", "");
        cls.put("student_count", "");
        model.addAttribute("cls", cls);
        model.addAttribute("mode", "create");
        model.addAttribute("grades", classDao.optionGrades());
        return "class-form";
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> cls = classDao.findById(id);
        if (cls == null) {
            ra.addFlashAttribute("err", "班级不存在，可能已被删除");
            return "redirect:/classes";
        }
        model.addAttribute("cls", cls);
        model.addAttribute("mode", "edit");
        model.addAttribute("scheduleCnt", classDao.countSchedules(id));
        model.addAttribute("grades", classDao.optionGrades());
        return "class-form";
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer classId,
                       @RequestParam(required = false) String classNo,
                       @RequestParam(required = false) String name,
                       @RequestParam(required = false) String major,
                       @RequestParam(required = false) String grade,
                       @RequestParam(required = false) String studentCount,
                       Model model, RedirectAttributes ra) {

        classNo = trim(classNo);
        name = trim(name);
        major = trim(major);
        grade = trim(grade);
        studentCount = trim(studentCount);

        String err = validate(classNo, name, major, grade, studentCount, classId);
        if (err != null) {
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("class_id", classId);
            form.put("class_no", classNo);
            form.put("name", name);
            form.put("major", major);
            form.put("grade", grade);
            form.put("student_count", studentCount);

            model.addAttribute("cls", form);
            model.addAttribute("mode", classId == null ? "create" : "edit");
            model.addAttribute("err", err);
            if (classId != null) {
                model.addAttribute("scheduleCnt", classDao.countSchedules(classId));
            }
            model.addAttribute("grades", classDao.optionGrades());
            return "class-form";
        }

        String majorVal = major.isEmpty() ? null : major;
        String gradeVal = grade.isEmpty() ? null : grade;
        Integer countVal = studentCount.isEmpty() ? null : Integer.valueOf(studentCount);

        try {
            if (classId == null) {
                classDao.insert(classNo, name, majorVal, gradeVal, countVal);
                ra.addFlashAttribute("msg", "已新增班级 " + name + "（" + classNo + "）");
            } else if (classDao.update(classId, classNo, name, majorVal, gradeVal, countVal) == 0) {
                ra.addFlashAttribute("err", "班级不存在，可能已被删除");
                return "redirect:/classes";
            } else {
                ra.addFlashAttribute("msg", "已保存班级 " + name + "（" + classNo + "）");
            }
        } catch (RuntimeException e) {
            model.addAttribute("cls", Map.of(
                    "class_id", classId == null ? "" : classId,
                    "class_no", classNo, "name", name,
                    "major", major, "grade", grade,
                    "student_count", studentCount));
            model.addAttribute("mode", classId == null ? "create" : "edit");
            model.addAttribute("err", "保存失败：班级号可能已被占用，或数据违反约束");
            model.addAttribute("grades", classDao.optionGrades());
            return "class-form";
        }
        return "redirect:/classes";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> cls = classDao.findById(id);
        if (cls == null) {
            ra.addFlashAttribute("err", "班级不存在，可能已被删除");
            return "redirect:/classes";
        }
        String label = cls.get("name") + "（" + cls.get("class_no") + "）";

        long scheduleCnt = classDao.countSchedules(id);
        try {
            classDao.deleteCascade(id);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "删除失败：该班级仍有其他关联数据，已回滚");
            return "redirect:/classes";
        }
        String suffix = scheduleCnt > 0 ? "，同时删除 " + scheduleCnt + " 条排课记录" : "";
        ra.addFlashAttribute("msg", "已删除班级 " + label + suffix);
        return "redirect:/classes";
    }

    // ---------------- 内部 ----------------
    /** 返回错误提示，null 表示通过 */
    private String validate(String classNo, String name, String major, String grade,
                            String studentCount, Integer classId) {
        if (classNo.isEmpty()) return "班级号不能为空";
        if (classNo.length() > 20) return "班级号不能超过 20 个字符";
        if (name.isEmpty()) return "班级名称不能为空";
        if (name.length() > 50) return "班级名称不能超过 50 个字符";
        if (major.length() > 50) return "专业不能超过 50 个字符";
        if (grade.length() > 10) return "年级不能超过 10 个字符";
        if (!studentCount.isEmpty()) {
            try {
                int c = Integer.parseInt(studentCount);
                if (c < 1 || c > 2000) return "班级人数请填 1 ~ 2000 之间的整数";
            } catch (NumberFormatException e) {
                return "班级人数必须是整数";
            }
        }
        if (classDao.classNoExists(classNo, classId)) return "班级号「" + classNo + "」已存在，请换一个";
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
