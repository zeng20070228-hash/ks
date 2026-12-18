package com.example.ks.controller;

import com.example.ks.dao.ScheduleDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 排课管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * <p>
 * 核心是保存前的冲突检测：教室、教师、班级三个维度各自独立检测，
 * 只要有一个维度命中就不允许保存，并把冲突的具体记录告诉用户。
 */
@Controller
@RequestMapping("/schedules")
public class ScheduleController {

    /** 学期周数上限，超出视为录入错误 */
    private static final int MAX_WEEK = 30;
    private static final List<String> WEEK_TYPES = List.of("全", "单", "双");

    private final ScheduleDao scheduleDao;

    public ScheduleController(ScheduleDao scheduleDao) {
        this.scheduleDao = scheduleDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) Integer roomId,
                       @RequestParam(required = false) Integer teacherId,
                       @RequestParam(required = false) Integer classId,
                       @RequestParam(required = false) Integer dayOfWeek,
                       Model model) {
        List<Map<String, Object>> list = scheduleDao.search(roomId, teacherId, classId, dayOfWeek);

        model.addAttribute("schedules", list);
        model.addAttribute("roomId", roomId);
        model.addAttribute("teacherId", teacherId);
        model.addAttribute("classId", classId);
        model.addAttribute("dayOfWeek", dayOfWeek);
        model.addAttribute("rooms", scheduleDao.optionRooms());
        model.addAttribute("teachers", scheduleDao.optionTeachers());
        model.addAttribute("classes", scheduleDao.optionClasses());
        model.addAttribute("dayNames", DAY_NAMES);
        return "schedules";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> form = new LinkedHashMap<>();
        /* 所有键都要存在：SpEL 对 Map 取不存在的键会抛 EL1008E，模板里的 th:if 会用到 */
        form.put("schedule_id", null);
        form.put("room_id", null);
        form.put("slot_id", null);
        form.put("course_id", null);
        form.put("teacher_id", null);
        form.put("class_id", null);
        form.put("start_week", 1);
        form.put("end_week", 16);
        form.put("week_type", "全");
        return renderForm(model, form, "create", null);
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> row = scheduleDao.findById(id);
        if (row == null) {
            ra.addFlashAttribute("err", "排课记录不存在，可能已被删除");
            return "redirect:/schedules";
        }
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("schedule_id", row.get("schedule_id"));
        form.put("room_id", row.get("room_id"));
        form.put("slot_id", row.get("slot_id"));
        form.put("course_id", row.get("course_id"));
        form.put("teacher_id", row.get("teacher_id"));
        form.put("class_id", row.get("class_id"));
        form.put("start_week", row.get("start_week"));
        form.put("end_week", row.get("end_week"));
        form.put("week_type", row.get("week_type"));
        return renderForm(model, form, "edit", null);
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer scheduleId,
                       @RequestParam(required = false) Integer roomId,
                       @RequestParam(required = false) Integer slotId,
                       @RequestParam(required = false) Integer courseId,
                       @RequestParam(required = false) Integer teacherId,
                       @RequestParam(required = false) Integer classId,
                       @RequestParam(required = false) String startWeek,
                       @RequestParam(required = false) String endWeek,
                       @RequestParam(required = false) String weekType,
                       Model model, RedirectAttributes ra) {

        Map<String, Object> form = new LinkedHashMap<>();
        form.put("schedule_id", scheduleId);
        form.put("room_id", roomId);
        form.put("slot_id", slotId);
        form.put("course_id", courseId);
        form.put("teacher_id", teacherId);
        form.put("class_id", classId);
        form.put("start_week", startWeek);
        form.put("end_week", endWeek);
        form.put("week_type", weekType == null ? "全" : weekType);

        String mode = scheduleId == null ? "create" : "edit";

        // ---- 1. 基础校验 ----
        String err = validateBasics(roomId, slotId, courseId, teacherId, classId, startWeek, endWeek, weekType);
        if (err != null) {
            return renderForm(model, form, mode, err);
        }

        int sw = Integer.parseInt(startWeek.trim());
        int ew = Integer.parseInt(endWeek.trim());
        String wt = weekType == null || weekType.isBlank() ? "全" : weekType.trim();

        // ---- 2. 业务校验：教室状态与容量 ----
        Map<String, Object> room = scheduleDao.roomBasic(roomId);
        if (room == null) {
            return renderForm(model, form, mode, "所选教室不存在，可能已被删除");
        }
        if ("维修".equals(room.get("status"))) {
            return renderForm(model, form, mode,
                    "「" + room.get("room_no") + "」当前状态为维修，不能排课；请先解除维修状态。");
        }
        Object capObj = room.get("capacity");
        int capacity = capObj == null ? 0 : ((Number) capObj).intValue();

        Map<String, Object> clazz = scheduleDao.classBasic(classId);
        if (clazz == null) {
            return renderForm(model, form, mode, "所选班级不存在，可能已被删除");
        }
        Object stuObj = clazz.get("student_count");
        int studentCount = stuObj == null ? 0 : ((Number) stuObj).intValue();
        if (studentCount > capacity) {
            return renderForm(model, form, mode,
                    "「" + clazz.get("name") + "」共 " + studentCount + " 人，超过「"
                    + room.get("room_no") + "」的容量 " + capacity + " 人，请换一间大教室。");
        }

        // ---- 3. 冲突检测：教室 / 教师 / 班级 ----
        /* 同一条已有排课可能同时命中三个维度，按记录合并成一条提示，避免重复刷屏 */
        Map<Integer, Map<String, Object>> conflictRows = new LinkedHashMap<>();
        Map<Integer, List<String>> conflictDims = new LinkedHashMap<>();
        collectConflicts(conflictRows, conflictDims, "教室", "room_id", roomId,
                slotId, sw, ew, wt, scheduleId);
        collectConflicts(conflictRows, conflictDims, "教师", "teacher_id", teacherId,
                slotId, sw, ew, wt, scheduleId);
        collectConflicts(conflictRows, conflictDims, "班级", "class_id", classId,
                slotId, sw, ew, wt, scheduleId);

        if (!conflictRows.isEmpty()) {
            List<String> lines = new ArrayList<>();
            for (Map.Entry<Integer, Map<String, Object>> en : conflictRows.entrySet()) {
                Map<String, Object> row = en.getValue();
                lines.add("「" + row.get("room_no") + " / " + row.get("course_name") + " / "
                        + row.get("teacher_name") + " / " + row.get("class_name") + "（"
                        + row.get("start_week") + "-" + row.get("end_week") + " 周 "
                        + row.get("week_type") + "）」已被占用，冲突维度："
                        + String.join("、", conflictDims.get(en.getKey())));
            }
            return renderForm(model, form, mode,
                    "存在排课冲突，未保存：" + String.join("；", lines));
        }

        // ---- 4. 落库 ----
        try {
            if (scheduleId == null) {
                scheduleDao.insert(roomId, slotId, courseId, teacherId, classId, sw, ew, wt);
                ra.addFlashAttribute("msg", "已新增排课：" + room.get("room_no") + " " + slotLabel(sw, ew, wt));
            } else {
                scheduleDao.update(scheduleId, roomId, slotId, courseId, teacherId, classId, sw, ew, wt);
                ra.addFlashAttribute("msg", "已保存排课：" + room.get("room_no") + " " + slotLabel(sw, ew, wt));
            }
        } catch (RuntimeException e) {
            /* 并发下可能撞上 uk_room_slot_week 唯一键，这里兜一层，别把 500 抛给用户 */
            return renderForm(model, form, mode,
                    "保存失败：同一教室的该时段与周次已存在完全相同的排课记录。");
        }
        return "redirect:/schedules";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> row = scheduleDao.findById(id);
        if (row == null) {
            ra.addFlashAttribute("err", "排课记录不存在，可能已被删除");
            return "redirect:/schedules";
        }
        scheduleDao.delete(id);
        ra.addFlashAttribute("msg", "已删除「" + row.get("room_no") + " / "
                + row.get("course_name") + "」的排课记录");
        return "redirect:/schedules";
    }

    // ---------------- 内部 ----------------

    private String validateBasics(Integer roomId, Integer slotId, Integer courseId,
                                  Integer teacherId, Integer classId,
                                  String startWeek, String endWeek, String weekType) {
        if (roomId == null) return "请选择教室";
        if (slotId == null) return "请选择时间段";
        if (courseId == null) return "请选择课程";
        if (teacherId == null) return "请选择授课教师";
        if (classId == null) return "请选择上课班级";

        String sw = startWeek == null ? "" : startWeek.trim();
        String ew = endWeek == null ? "" : endWeek.trim();
        if (sw.isEmpty() || ew.isEmpty()) return "起始周与结束周都要填";

        int s, e;
        try {
            s = Integer.parseInt(sw);
            e = Integer.parseInt(ew);
        } catch (NumberFormatException ex) {
            return "周次必须是整数";
        }
        if (s < 1 || e < 1 || s > MAX_WEEK || e > MAX_WEEK) {
            return "周次请填 1 ~ " + MAX_WEEK + " 之间的整数";
        }
        if (s > e) return "起始周不能大于结束周";

        if (weekType != null && !weekType.isBlank() && !WEEK_TYPES.contains(weekType.trim())) {
            return "单双周取值不合法";
        }
        return null;
    }

    /** 单个维度的冲突检测：命中的记录按 schedule_id 归并，维度名累加到 dims 里 */
    private void collectConflicts(Map<Integer, Map<String, Object>> rowsOut,
                                  Map<Integer, List<String>> dimsOut,
                                  String label, String dimCol, int value,
                                  int slotId, int startWeek, int endWeek, String weekType,
                                  Integer excludeId) {
        List<Map<String, Object>> rows = scheduleDao.conflicts(dimCol, value, slotId,
                startWeek, endWeek, weekType, excludeId);
        for (Map<String, Object> row : rows) {
            int key = ((Number) row.get("schedule_id")).intValue();
            rowsOut.putIfAbsent(key, row);
            dimsOut.computeIfAbsent(key, k -> new ArrayList<>()).add(label);
        }
    }

    private String slotLabel(int startWeek, int endWeek, String weekType) {
        return startWeek + "-" + endWeek + " 周 " + weekType;
    }

    private String renderForm(Model model, Map<String, Object> form, String mode, String err) {
        model.addAttribute("schedule", form);
        model.addAttribute("mode", mode);
        if (err != null) {
            model.addAttribute("err", err);
        }
        model.addAttribute("rooms", scheduleDao.optionRooms());
        model.addAttribute("slots", scheduleDao.optionSlots());
        model.addAttribute("courses", scheduleDao.optionCourses());
        model.addAttribute("teachers", scheduleDao.optionTeachers());
        model.addAttribute("classes", scheduleDao.optionClasses());
        model.addAttribute("weekTypes", WEEK_TYPES);
        return "schedule-form";
    }

    private static final Map<Integer, String> DAY_NAMES = new LinkedHashMap<>();

    static {
        DAY_NAMES.put(1, "周一");
        DAY_NAMES.put(2, "周二");
        DAY_NAMES.put(3, "周三");
        DAY_NAMES.put(4, "周四");
        DAY_NAMES.put(5, "周五");
        DAY_NAMES.put(6, "周六");
        DAY_NAMES.put(7, "周日");
    }
}
