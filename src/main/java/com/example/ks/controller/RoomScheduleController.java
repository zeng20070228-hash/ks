package com.example.ks.controller;

import com.example.ks.dao.RoomScheduleDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教室安排：空闲查询与单间教室周课表合并在同一个页面。
 * <p>
 * 不带 roomId 时是列表模式——按星期、大节、周次区间、单双周、容量下限反查空闲教室，
 * 结果表里直接给出该时段的空闲开始/结束时间；
 * 带 roomId 时是单间模式——用「星期 × 大节」网格展示这间教室在指定教学周的占用情况，
 * 并把每天连续空闲的大节合并成段，列出空闲的开始与结束时间。
 * 两种模式的判定口径一致：教室状态为「可用」且该时段在所选周次内没有冲突排课。
 */
@Controller
public class RoomScheduleController {

    private static final Map<Integer, String> DAY_NAMES = new LinkedHashMap<>();
    private static final List<String> WEEK_TYPES = List.of("全", "单", "双");

    static {
        DAY_NAMES.put(1, "周一");
        DAY_NAMES.put(2, "周二");
        DAY_NAMES.put(3, "周三");
        DAY_NAMES.put(4, "周四");
        DAY_NAMES.put(5, "周五");
    }

    private final RoomScheduleDao roomScheduleDao;

    public RoomScheduleController(RoomScheduleDao roomScheduleDao) {
        this.roomScheduleDao = roomScheduleDao;
    }

    @GetMapping("/room-schedule")
    public String page(@RequestParam(required = false) Integer roomId,
                       @RequestParam(defaultValue = "1") int week,
                       @RequestParam(defaultValue = "1") int day,
                       @RequestParam(defaultValue = "1") int section,
                       @RequestParam(defaultValue = "1") int startWeek,
                       @RequestParam(defaultValue = "16") int endWeek,
                       @RequestParam(defaultValue = "全") String weekType,
                       @RequestParam(defaultValue = "0") int minCapacity,
                       Model model, RedirectAttributes ra) {
        model.addAttribute("dayNames", DAY_NAMES);
        if (roomId != null) {
            return roomView(roomId, week, model, ra);
        }
        return listView(day, section, startWeek, endWeek, weekType, minCapacity, model);
    }

    // ---------------- 列表模式：某时段哪些教室空闲 ----------------

    private String listView(int day, int section, int startWeek, int endWeek,
                            String weekType, int minCapacity, Model model) {
        String wt = weekType == null ? "全" : weekType.trim();
        String err = validate(day, section, startWeek, endWeek, wt, minCapacity);

        List<Map<String, Object>> rooms = List.of();
        Map<String, Object> slot = null;
        if (err == null) {
            rooms = roomScheduleDao.freeRooms(day, section, startWeek, endWeek, wt, minCapacity);
            slot = roomScheduleDao.slotTime(day, section);
        }

        model.addAttribute("mode", "list");
        model.addAttribute("rooms", rooms);
        model.addAttribute("slot", slot);
        model.addAttribute("err", err);
        model.addAttribute("day", day);
        model.addAttribute("section", section);
        model.addAttribute("startWeek", startWeek);
        model.addAttribute("endWeek", endWeek);
        model.addAttribute("weekType", wt);
        model.addAttribute("minCapacity", minCapacity);
        model.addAttribute("dayName", DAY_NAMES.getOrDefault(day, ""));
        model.addAttribute("weekTypes", WEEK_TYPES);
        model.addAttribute("sections", roomScheduleDao.sectionOptions());
        return "room-schedule";
    }

    private String validate(int day, int section, int startWeek, int endWeek,
                            String weekType, int minCapacity) {
        if (day < 1 || day > 5) return "星期只能选周一至周五（时间段表只定义了 5 个工作日）";
        if (section < 1 || section > 5) return "大节请选择第 1~5 大节";
        if (startWeek < 1 || endWeek < 1 || startWeek > 30 || endWeek > 30) {
            return "周次请填 1 ~ 30 之间的整数";
        }
        if (startWeek > endWeek) return "起始周不能大于结束周";
        if (!WEEK_TYPES.contains(weekType)) return "单双周只能是 全 / 单 / 双";
        if (minCapacity < 0 || minCapacity > 1000) return "容量下限请填 0 ~ 1000 之间的整数";
        return null;
    }

    // ---------------- 单间模式：某间教室的周课表 ----------------

    private String roomView(int roomId, int week, Model model, RedirectAttributes ra) {
        Map<String, Object> room = roomScheduleDao.findRoom(roomId);
        if (room == null) {
            ra.addFlashAttribute("err", "教室不存在，可能已被删除");
            return "redirect:/room-schedule";
        }

        String err = null;
        if (week < 1 || week > 30) {
            err = "周次请填 1 ~ 30 之间的整数，已按第 1 周显示";
            week = 1;
        }
        String weekType = (week % 2 == 1) ? "单" : "双";
        boolean closed = !"可用".equals(room.get("status"));

        // 时间段索引：key = 星期 * 10 + 大节
        Map<Integer, Map<String, Object>> slotByDaySec = new HashMap<>();
        for (Map<String, Object> s : roomScheduleDao.slots()) {
            slotByDaySec.put(intOf(s.get("day_of_week")) * 10 + intOf(s.get("section_no")), s);
        }

        // 本周生效的排课：key = slot_id
        Map<Integer, Map<String, Object>> schedBySlot = new HashMap<>();
        for (Map<String, Object> sc : roomScheduleDao.weekSchedules(roomId, week, weekType)) {
            schedBySlot.put(intOf(sc.get("slot_id")), sc);
        }

        boolean[][] free = new boolean[6][6];
        List<Map<String, Object>> rows = new ArrayList<>();
        int freeCount = 0;

        for (int section = 1; section <= 5; section++) {
            Map<String, Object> row = new LinkedHashMap<>();
            Map<String, Object> head = slotByDaySec.get(10 + section);
            row.put("section_no", section);
            row.put("start_hm", head == null ? "" : head.get("start_hm"));
            row.put("end_hm", head == null ? "" : head.get("end_hm"));

            List<Map<String, Object>> cells = new ArrayList<>();
            for (int day = 1; day <= 5; day++) {
                Map<String, Object> sl = slotByDaySec.get(day * 10 + section);
                int slotId = sl == null ? 0 : intOf(sl.get("slot_id"));
                Map<String, Object> sc = schedBySlot.get(slotId);

                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("slot_id", slotId);
                cell.put("day_of_week", day);
                cell.put("section_no", section);
                cell.put("start_hm", sl == null ? "" : sl.get("start_hm"));
                cell.put("end_hm", sl == null ? "" : sl.get("end_hm"));

                boolean isFree = !closed && sc == null;
                cell.put("state", closed ? "closed" : (sc != null ? "busy" : "free"));
                cell.put("course_name", sc == null ? null : sc.get("course_name"));
                cell.put("course_no", sc == null ? null : sc.get("course_no"));
                cell.put("teacher_name", sc == null ? null : sc.get("teacher_name"));
                cell.put("teacher_title", sc == null ? null : sc.get("teacher_title"));
                cell.put("class_name", sc == null ? null : sc.get("class_name"));
                cell.put("start_week", sc == null ? null : sc.get("start_week"));
                cell.put("end_week", sc == null ? null : sc.get("end_week"));
                cell.put("week_type", sc == null ? null : sc.get("week_type"));

                if (isFree) {
                    free[day][section] = true;
                    freeCount++;
                }
                cells.add(cell);
            }
            row.put("cells", cells);
            rows.add(row);
        }

        // 每天把连续空闲的大节合并成一段：起止时间取首尾大节的开始与结束时间
        List<Map<String, Object>> freeRanges = new ArrayList<>();
        for (int day = 1; day <= 5; day++) {
            int from = -1, to = -1;
            for (int section = 1; section <= 5; section++) {
                if (free[day][section]) {
                    if (from == -1) from = section;
                    to = section;
                } else if (from != -1) {
                    freeRanges.add(range(day, from, to, slotByDaySec));
                    from = -1;
                }
            }
            if (from != -1) freeRanges.add(range(day, from, to, slotByDaySec));
        }

        model.addAttribute("mode", "room");
        model.addAttribute("room", room);
        model.addAttribute("rows", rows);
        model.addAttribute("freeRanges", freeRanges);
        model.addAttribute("freeCount", freeCount);
        model.addAttribute("week", week);
        model.addAttribute("weekTypeLabel", "单".equals(weekType) ? "单周" : "双周");
        model.addAttribute("prevWeek", Math.max(1, week - 1));
        model.addAttribute("nextWeek", Math.min(30, week + 1));
        model.addAttribute("weeks", weeks());
        model.addAttribute("closed", closed);
        model.addAttribute("err", err);
        return "room-schedule";
    }

    private Map<String, Object> range(int day, int from, int to,
                                      Map<Integer, Map<String, Object>> slotByDaySec) {
        Map<String, Object> s1 = slotByDaySec.get(day * 10 + from);
        Map<String, Object> s2 = slotByDaySec.get(day * 10 + to);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("day_of_week", day);
        m.put("day_name", DAY_NAMES.getOrDefault(day, ""));
        m.put("section_label", from == to ? "第 " + from + " 大节" : "第 " + from + "-" + to + " 大节");
        m.put("start_hm", s1 == null ? "" : s1.get("start_hm"));
        m.put("end_hm", s2 == null ? "" : s2.get("end_hm"));
        return m;
    }

    private static List<Integer> weeks() {
        List<Integer> list = new ArrayList<>();
        for (int i = 1; i <= 30; i++) list.add(i);
        return list;
    }

    private static int intOf(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
