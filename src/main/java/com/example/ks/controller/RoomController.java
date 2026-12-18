package com.example.ks.controller;

import com.example.ks.dao.RoomDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教室管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * 删除采用级联：同一事务里一并删除该教室的借用、排课、设备关联，再删教室本人。
 */
@Controller
@RequestMapping("/rooms")
public class RoomController {

    /** 类型与状态用固定字典，避免录入脏数据 */
    private static final List<String> TYPES = List.of("普通", "多媒体", "机房", "阶梯");
    private static final List<String> STATUS_LIST = List.of("可用", "维修");

    private final RoomDao roomDao;

    public RoomController(RoomDao roomDao) {
        this.roomDao = roomDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) String keyword,
                       @RequestParam(required = false) String status,
                       Model model) {
        List<Map<String, Object>> rooms = roomDao.search(keyword, status);
        long available = rooms.stream().filter(r -> "可用".equals(r.get("status"))).count();

        model.addAttribute("rooms", rooms);
        model.addAttribute("available", available);
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("status", status == null ? "" : status);
        return "rooms";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> room = new LinkedHashMap<>();
        /* room_id 必须显式放进去：SpEL 对 Map 取不存在的键会抛异常，模板里的 th:if 会用到它 */
        room.put("room_id", null);
        room.put("room_no", "");
        room.put("building", "");
        room.put("floor", null);
        room.put("capacity", null);
        room.put("room_type", "多媒体");
        room.put("status", "可用");
        model.addAttribute("room", room);
        model.addAttribute("mode", "create");
        fillDict(model);
        return "room-form";
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> room = roomDao.findById(id);
        if (room == null) {
            ra.addFlashAttribute("err", "教室不存在，可能已被删除");
            return "redirect:/rooms";
        }
        model.addAttribute("room", room);
        model.addAttribute("mode", "edit");
        model.addAttribute("scheduleCnt", roomDao.countSchedules(id));
        model.addAttribute("borrowCnt", roomDao.countBorrows(id));
        fillDict(model);
        return "room-form";
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer roomId,
                       @RequestParam(required = false) String roomNo,
                       @RequestParam(required = false) String building,
                       @RequestParam(required = false) String floor,
                       @RequestParam(required = false) String capacity,
                       @RequestParam(required = false) String roomType,
                       @RequestParam(required = false) String status,
                       Model model, RedirectAttributes ra) {

        roomNo = trim(roomNo);
        building = trim(building);
        floor = trim(floor);
        capacity = trim(capacity);
        roomType = trim(roomType);
        status = trim(status);

        String err = validate(roomNo, building, floor, capacity, roomId);
        if (err != null) {
            /* 校验失败：把用户刚填的值带回表单，不让他重打一遍 */
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("room_id", roomId);
            form.put("room_no", roomNo);
            form.put("building", building);
            form.put("floor", floor);
            form.put("capacity", capacity);
            form.put("room_type", roomType);
            form.put("status", status);

            model.addAttribute("room", form);
            model.addAttribute("mode", roomId == null ? "create" : "edit");
            model.addAttribute("err", err);
            if (roomId != null) {
                model.addAttribute("scheduleCnt", roomDao.countSchedules(roomId));
                model.addAttribute("borrowCnt", roomDao.countBorrows(roomId));
            }
            fillDict(model);
            return "room-form";
        }

        Integer floorVal = floor.isEmpty() ? null : Integer.valueOf(floor);
        int cap = Integer.parseInt(capacity);
        if (roomType.isEmpty()) roomType = "普通";
        if (status.isEmpty()) status = "可用";

        try {
            if (roomId == null) {
                roomDao.insert(roomNo, building, floorVal, cap, roomType, status);
                ra.addFlashAttribute("msg", "已新增教室 " + roomNo);
            } else {
                roomDao.update(roomId, roomNo, building, floorVal, cap, roomType, status);
                ra.addFlashAttribute("msg", "已保存教室 " + roomNo);
            }
        } catch (RuntimeException e) {
            /* 并发下可能撞上唯一约束，这里兜一层，别把 500 抛给用户 */
            model.addAttribute("room", Map.of(
                    "room_id", roomId == null ? "" : roomId,
                    "room_no", roomNo, "building", building,
                    "floor", floor, "capacity", capacity,
                    "room_type", roomType, "status", status));
            model.addAttribute("mode", roomId == null ? "create" : "edit");
            model.addAttribute("err", "保存失败：房间号可能已被占用，或数据违反约束");
            fillDict(model);
            return "room-form";
        }
        return "redirect:/rooms";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> room = roomDao.findById(id);
        if (room == null) {
            ra.addFlashAttribute("err", "教室不存在，可能已被删除");
            return "redirect:/rooms";
        }
        String no = String.valueOf(room.get("room_no"));

        long scheduleCnt = roomDao.countSchedules(id);
        long borrowCnt = roomDao.countBorrows(id);
        long equipCnt = roomDao.countEquipments(id);
        try {
            roomDao.deleteCascade(id);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "删除失败：该教室仍有其他关联数据，已回滚");
            return "redirect:/rooms";
        }
        ra.addFlashAttribute("msg", "已删除教室 " + no
                + cascadeSuffix(scheduleCnt, borrowCnt, equipCnt));
        return "redirect:/rooms";
    }

    /** 拼接级联删除提示：只列出非零的条数 */
    private static String cascadeSuffix(long scheduleCnt, long borrowCnt, long equipCnt) {
        if (scheduleCnt == 0 && borrowCnt == 0 && equipCnt == 0) return "";
        StringBuilder sb = new StringBuilder("，同时删除 ");
        boolean first = true;
        if (scheduleCnt > 0) { sb.append(scheduleCnt).append(" 条排课"); first = false; }
        if (borrowCnt > 0) { if (!first) sb.append("、"); sb.append(borrowCnt).append(" 条借用"); first = false; }
        if (equipCnt > 0) { if (!first) sb.append("、"); sb.append(equipCnt).append(" 条设备关联"); }
        return sb.toString();
    }

    // ---------------- 内部 ----------------
    private void fillDict(Model model) {
        model.addAttribute("types", TYPES);
        model.addAttribute("statusList", STATUS_LIST);
    }

    /** 返回错误提示，null 表示通过 */
    private String validate(String roomNo, String building, String floor, String capacity,
                            Integer roomId) {
        if (roomNo.isEmpty()) return "房间号不能为空";
        if (roomNo.length() > 20) return "房间号不能超过 20 个字符";
        if (building.isEmpty()) return "楼栋不能为空";
        if (building.length() > 30) return "楼栋不能超过 30 个字符";

        if (!floor.isEmpty()) {
            try {
                int f = Integer.parseInt(floor);
                if (f < -3 || f > 120) return "楼层请填 -3 ~ 120 之间的整数";
            } catch (NumberFormatException e) {
                return "楼层必须是整数";
            }
        }
        if (capacity.isEmpty()) return "容纳人数不能为空";
        try {
            if (Integer.parseInt(capacity) <= 0) return "容纳人数必须大于 0";
        } catch (NumberFormatException e) {
            return "容纳人数必须是正整数";
        }
        if (roomDao.roomNoExists(roomNo, roomId)) return "房间号「" + roomNo + "」已存在，请换一个";
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
