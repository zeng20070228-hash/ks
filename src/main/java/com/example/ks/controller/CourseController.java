package com.example.ks.controller;

import com.example.ks.dao.CourseDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 课程管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * 删除采用级联：同一事务里一并删除该课程的排课记录，再删课程本人。
 */
@Controller
@RequestMapping("/courses")
public class CourseController {

    /** 课程类型用固定字典，避免录入脏数据 */
    private static final List<String> TYPES = List.of("必修", "选修");

    private final CourseDao courseDao;

    public CourseController(CourseDao courseDao) {
        this.courseDao = courseDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) String keyword,
                       @RequestParam(required = false) String courseType,
                       Model model) {
        List<Map<String, Object>> courses = courseDao.search(keyword, courseType);

        model.addAttribute("courses", courses);
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("courseType", courseType == null ? "" : courseType);
        model.addAttribute("types", TYPES);
        return "courses";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> course = new LinkedHashMap<>();
        /* 所有键都要显式放进去：SpEL 对 Map 取不存在的键会抛异常 */
        course.put("course_id", null);
        course.put("course_no", "");
        course.put("name", "");
        course.put("credit", "");
        course.put("hours", "");
        course.put("course_type", "必修");
        course.put("need_equipment", "");
        model.addAttribute("course", course);
        model.addAttribute("mode", "create");
        fillDict(model);
        return "course-form";
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> course = courseDao.findById(id);
        if (course == null) {
            ra.addFlashAttribute("err", "课程不存在，可能已被删除");
            return "redirect:/courses";
        }
        model.addAttribute("course", course);
        model.addAttribute("mode", "edit");
        model.addAttribute("scheduleCnt", courseDao.countSchedules(id));
        fillDict(model);
        return "course-form";
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer courseId,
                       @RequestParam(required = false) String courseNo,
                       @RequestParam(required = false) String name,
                       @RequestParam(required = false) String credit,
                       @RequestParam(required = false) String hours,
                       @RequestParam(required = false) String courseType,
                       @RequestParam(required = false) String needEquipment,
                       Model model, RedirectAttributes ra) {

        courseNo = trim(courseNo);
        name = trim(name);
        credit = trim(credit);
        hours = trim(hours);
        courseType = trim(courseType);
        needEquipment = trim(needEquipment);

        String err = validate(courseNo, name, credit, hours, courseType, needEquipment, courseId);
        if (err != null) {
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("course_id", courseId);
            form.put("course_no", courseNo);
            form.put("name", name);
            form.put("credit", credit);
            form.put("hours", hours);
            form.put("course_type", courseType);
            form.put("need_equipment", needEquipment);

            model.addAttribute("course", form);
            model.addAttribute("mode", courseId == null ? "create" : "edit");
            model.addAttribute("err", err);
            if (courseId != null) {
                model.addAttribute("scheduleCnt", courseDao.countSchedules(courseId));
            }
            fillDict(model);
            return "course-form";
        }

        BigDecimal creditVal = credit.isEmpty() ? null : new BigDecimal(credit);
        Integer hoursVal = hours.isEmpty() ? null : Integer.valueOf(hours);
        String typeVal = courseType.isEmpty() ? "必修" : courseType;
        String equipVal = needEquipment.isEmpty() ? null : needEquipment;

        try {
            if (courseId == null) {
                courseDao.insert(courseNo, name, creditVal, hoursVal, typeVal, equipVal);
                ra.addFlashAttribute("msg", "已新增课程 " + name + "（" + courseNo + "）");
            } else if (courseDao.update(courseId, courseNo, name, creditVal, hoursVal, typeVal, equipVal) == 0) {
                ra.addFlashAttribute("err", "课程不存在，可能已被删除");
                return "redirect:/courses";
            } else {
                ra.addFlashAttribute("msg", "已保存课程 " + name + "（" + courseNo + "）");
            }
        } catch (RuntimeException e) {
            model.addAttribute("course", Map.of(
                    "course_id", courseId == null ? "" : courseId,
                    "course_no", courseNo, "name", name,
                    "credit", credit, "hours", hours,
                    "course_type", courseType, "need_equipment", needEquipment));
            model.addAttribute("mode", courseId == null ? "create" : "edit");
            model.addAttribute("err", "保存失败：课程号可能已被占用，或数据违反约束");
            fillDict(model);
            return "course-form";
        }
        return "redirect:/courses";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> course = courseDao.findById(id);
        if (course == null) {
            ra.addFlashAttribute("err", "课程不存在，可能已被删除");
            return "redirect:/courses";
        }
        String label = course.get("name") + "（" + course.get("course_no") + "）";

        long scheduleCnt = courseDao.countSchedules(id);
        try {
            courseDao.deleteCascade(id);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "删除失败：该课程仍有其他关联数据，已回滚");
            return "redirect:/courses";
        }
        String suffix = scheduleCnt > 0 ? "，同时删除 " + scheduleCnt + " 条排课记录" : "";
        ra.addFlashAttribute("msg", "已删除课程 " + label + suffix);
        return "redirect:/courses";
    }

    // ---------------- 内部 ----------------
    private void fillDict(Model model) {
        model.addAttribute("types", TYPES);
    }

    /** 返回错误提示，null 表示通过 */
    private String validate(String courseNo, String name, String credit, String hours,
                            String courseType, String needEquipment, Integer courseId) {
        if (courseNo.isEmpty()) return "课程号不能为空";
        if (courseNo.length() > 20) return "课程号不能超过 20 个字符";
        if (name.isEmpty()) return "课程名称不能为空";
        if (name.length() > 80) return "课程名称不能超过 80 个字符";

        if (!credit.isEmpty()) {
            try {
                BigDecimal bd = new BigDecimal(credit);
                if (bd.compareTo(BigDecimal.ZERO) < 0 || bd.compareTo(new BigDecimal("99.9")) > 0) {
                    return "学分请填 0 ~ 99.9 之间的数";
                }
                if (bd.stripTrailingZeros().scale() > 1) {
                    return "学分最多保留 1 位小数";
                }
            } catch (NumberFormatException e) {
                return "学分必须是数字，例如 3.5";
            }
        }
        if (!hours.isEmpty()) {
            try {
                int h = Integer.parseInt(hours);
                if (h < 1 || h > 1000) return "学时请填 1 ~ 1000 之间的整数";
            } catch (NumberFormatException e) {
                return "学时必须是整数";
            }
        }
        if (!courseType.isEmpty() && !TYPES.contains(courseType)) return "课程类型只能是必修或选修";
        if (needEquipment.length() > 50) return "所需设备不能超过 50 个字符";
        if (courseDao.courseNoExists(courseNo, courseId)) return "课程号「" + courseNo + "」已存在，请换一个";
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
