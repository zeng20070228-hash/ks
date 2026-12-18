package com.example.ks.controller;

import com.example.ks.dao.BorrowDao;
import com.example.ks.util.Db;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 教室预约（借用）：申请、审批、取消、候补队列。
 * <p>
 * 规则：批准后才锁定该教室+日期+大节；已被锁定时新申请进入候补队列，
 * 锁定释放后按顺序把第 1 位候补转为待审批申请。
 * 审批、取消与递补均走数据库过程（sp_audit_borrow / sp_cancel_borrow / sp_promote_waitlist），
 * 由 room_lock 唯一键与触发器兜底保证同一时段只有一条生效锁定。
 */
@Controller
@RequestMapping("/borrows")
public class BorrowController {

    private static final List<String> STATUSES = List.of("待审批", "已批准", "已驳回", "已取消");
    private static final String[] DAY_CN = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private final BorrowDao borrowDao;
    private final Db db;

    public BorrowController(BorrowDao borrowDao, Db db) {
        this.borrowDao = borrowDao;
        this.db = db;
    }

    // ---------------- 查 ----------------

    @GetMapping
    public String list(@RequestParam(required = false) String status,
                       @RequestParam(required = false) Integer teacherId,
                       Model model) {
        model.addAttribute("borrows", borrowDao.search(status, teacherId));
        model.addAttribute("waitlists", borrowDao.waitlist());
        model.addAttribute("status", status);
        model.addAttribute("teacherId", teacherId);
        model.addAttribute("statuses", STATUSES);
        model.addAttribute("teachers", borrowDao.optionTeachers());
        return "borrows";
    }

    // ---------------- 申请表单 ----------------

    @GetMapping("/new")
    public String createForm(@RequestParam(required = false) Integer roomId, Model model) {
        Map<String, Object> form = new LinkedHashMap<>();
        /* 所有键都要存在：SpEL 对 Map 取不存在的键会抛 EL1008E */
        form.put("borrow_id", null);
        form.put("room_id", roomId);
        form.put("section_no", 1);
        form.put("teacher_id", null);
        form.put("borrow_date", "");
        form.put("purpose", "");
        return renderForm(model, form, null);
    }

    // ---------------- 提交申请 ----------------

    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer roomId,
                       @RequestParam(required = false) Integer sectionNo,
                       @RequestParam(required = false) Integer teacherId,
                       @RequestParam(required = false) String borrowDate,
                       @RequestParam(required = false) String purpose,
                       Model model, RedirectAttributes ra) {

        Map<String, Object> form = new LinkedHashMap<>();
        form.put("borrow_id", null);
        form.put("room_id", roomId);
        form.put("section_no", sectionNo);
        form.put("teacher_id", teacherId);
        form.put("borrow_date", borrowDate);
        form.put("purpose", purpose);

        String p = purpose == null ? "" : purpose.trim();
        if (roomId == null) return renderForm(model, form, "请选择要借用的教室");
        if (sectionNo == null || sectionNo < 1 || sectionNo > 5) return renderForm(model, form, "请选择借用的大节（第 1~5 大节）");
        if (teacherId == null) return renderForm(model, form, "请选择申请人");
        if (borrowDate == null || borrowDate.isBlank()) return renderForm(model, form, "请选择借用日期");
        if (p.isEmpty()) return renderForm(model, form, "请填写借用用途");
        if (p.length() > 100) return renderForm(model, form, "借用用途不能超过 100 个字");

        LocalDate date;
        try {
            date = LocalDate.parse(borrowDate.trim());
        } catch (DateTimeParseException e) {
            return renderForm(model, form, "借用日期格式不正确，应为 yyyy-MM-dd");
        }
        if (date.isBefore(LocalDate.now())) {
            return renderForm(model, form, "借用日期不能早于今天（" + LocalDate.now() + "）");
        }

        /* LocalDate.getDayOfWeek()：1=周一 … 7=周日，与 time_slot.day_of_week 的口径一致 */
        int dayOfWeek = date.getDayOfWeek().getValue();
        Map<String, Object> slot = borrowDao.slotOf(dayOfWeek, sectionNo);
        if (slot == null) {
            return renderForm(model, form, DAY_CN[dayOfWeek] + "没有排课时间段定义，不能借用（只支持周一至周五）");
        }
        int slotId = ((Number) slot.get("slot_id")).intValue();

        Map<String, Object> room = borrowDao.roomBasic(roomId);
        if (room == null) return renderForm(model, form, "所选教室不存在，可能已被删除");
        if ("维修".equals(room.get("status"))) {
            return renderForm(model, form, "「" + room.get("room_no") + "」当前状态为维修，不能借用；请换一间教室");
        }
        if (borrowDao.scheduleOccupied(roomId, slotId)) {
            return renderForm(model, form, "「" + room.get("room_no") + "」" + DAY_CN[dayOfWeek]
                    + " 第 " + sectionNo + " 大节已有排课，不能预约；请换教室或时段");
        }

        String dateStr = date.toString();
        String slotDesc = "「" + room.get("room_no") + "」" + date + "（" + DAY_CN[dayOfWeek]
                + "）第 " + sectionNo + " 大节";

        /* 已被批准预约锁定 → 不占用，转入候补队列排队 */
        if (borrowDao.isLocked(roomId, slotId, dateStr)) {
            if (borrowDao.waitlistActiveExists(roomId, slotId, dateStr, teacherId)) {
                return renderForm(model, form, slotDesc + "已被锁定，你已在该时段的候补队列中，请勿重复登记");
            }
            int waitId;
            try {
                waitId = borrowDao.insertWaitlist(roomId, slotId, teacherId, dateStr, p);
            } catch (RuntimeException e) {
                return renderForm(model, form, "候补登记失败：数据库写入异常，请稍后重试");
            }
            int pos = borrowDao.waitlistPosition(roomId, slotId, dateStr, waitId);
            ra.addFlashAttribute("msg", slotDesc + "已被锁定，已加入候补队列（当前排第 " + pos
                    + " 位）；锁定释放后将按顺序递补为待审批申请");
            return "redirect:/borrows";
        }

        /* 未锁定：同一教师同一时段不重复提交待审批（不同教师可同时待审批，批准时才竞争锁定） */
        if (borrowDao.duplicatePendingExists(roomId, slotId, dateStr, teacherId)) {
            return renderForm(model, form, "你已提交过" + slotDesc + "的待审批申请，请勿重复提交");
        }

        try {
            borrowDao.insert(roomId, slotId, teacherId, dateStr, p);
        } catch (RuntimeException e) {
            return renderForm(model, form, "提交失败：数据库写入异常，请稍后重试");
        }
        ra.addFlashAttribute("msg", "已提交预约申请：" + room.get("room_no") + " " + date
                + "（" + DAY_CN[dayOfWeek] + "）第 " + sectionNo + " 大节，当前状态为待审批（批准后才锁定该时段）");
        return "redirect:/borrows";
    }

    // ---------------- 审批（管理员） ----------------

    @PostMapping("/{id}/audit")
    public String audit(@PathVariable int id,
                        @RequestParam String action,
                        HttpSession session,
                        RedirectAttributes ra) {
        Map<String, Object> user = currentUser(session);
        if (user == null || !"ADMIN".equals(user.get("role"))) {
            ra.addFlashAttribute("err", "没有审批权限：只有管理员（ADMIN）可以审批预约申请");
            return "redirect:/borrows";
        }
        if (!"通过".equals(action) && !"驳回".equals(action)) {
            ra.addFlashAttribute("err", "审批动作不合法，只能是「通过」或「驳回」");
            return "redirect:/borrows";
        }
        Map<String, Object> row = borrowDao.findById(id);
        if (row == null) {
            ra.addFlashAttribute("err", "预约记录不存在，可能已被删除");
            return "redirect:/borrows";
        }

        String result;
        try {
            result = db.callAuditBorrow(id, action, operatorName(user));
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "审批失败：数据库执行存储过程出错，请稍后重试");
            return "redirect:/borrows";
        }
        String prefix = "「" + row.get("room_no") + " / " + row.get("borrow_date") + "」";
        if (result != null && result.startsWith("失败")) {
            ra.addFlashAttribute("err", prefix + result);
        } else {
            ra.addFlashAttribute("msg", prefix + stripOk(result));
        }
        return "redirect:/borrows";
    }

    // ---------------- 取消 ----------------

    @PostMapping("/{id}/cancel")
    public String cancel(@PathVariable int id, HttpSession session, RedirectAttributes ra) {
        Map<String, Object> row = borrowDao.findById(id);
        if (row == null) {
            ra.addFlashAttribute("err", "预约记录不存在，可能已被删除");
            return "redirect:/borrows";
        }
        Map<String, Object> user = currentUser(session);
        String operator = user == null ? "system" : operatorName(user);
        String result;
        try {
            result = borrowDao.cancel(id, operator);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "取消失败：数据库执行存储过程出错，请稍后重试");
            return "redirect:/borrows";
        }
        String prefix = "「" + row.get("room_no") + " / " + row.get("borrow_date")
                + " " + row.get("slot_label") + "」";
        if (result != null && result.startsWith("失败")) {
            ra.addFlashAttribute("err", prefix + result);
        } else {
            ra.addFlashAttribute("msg", prefix + stripOk(result));
        }
        return "redirect:/borrows";
    }

    // ---------------- 候补 ----------------

    @PostMapping("/waitlist/{id}/cancel")
    public String cancelWaitlist(@PathVariable int id, RedirectAttributes ra) {
        int rows;
        try {
            rows = borrowDao.cancelWaitlist(id);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("err", "取消候补失败：数据库执行异常，请稍后重试");
            return "redirect:/borrows";
        }
        if (rows == 0) {
            ra.addFlashAttribute("err", "候补记录不存在，或已不是「候补中」，不能取消");
        } else {
            ra.addFlashAttribute("msg", "已取消该候补登记");
        }
        return "redirect:/borrows";
    }

    /** 存储过程返回「成功：xxx」，展示时去掉前缀 */
    private String stripOk(String result) {
        if (result == null) return "";
        return result.startsWith("成功：") ? result.substring(3) : result;
    }

    // ---------------- 内部 ----------------

    private String renderForm(Model model, Map<String, Object> form, String err) {
        model.addAttribute("borrow", form);
        if (err != null) model.addAttribute("err", err);
        model.addAttribute("rooms", borrowDao.optionRooms());
        model.addAttribute("sections", borrowDao.optionSections());
        model.addAttribute("teachers", borrowDao.optionTeachers());
        model.addAttribute("today", LocalDate.now().toString());
        return "borrow-form";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> currentUser(HttpSession session) {
        Object u = session.getAttribute("loginUser");
        return u instanceof Map ? (Map<String, Object>) u : null;
    }

    /** 审批人/操作人：优先真实姓名，没有则用登录名 */
    private String operatorName(Map<String, Object> user) {
        Object real = user.get("real_name");
        String name = real == null ? "" : real.toString().trim();
        return name.isEmpty() ? String.valueOf(user.get("username")) : name;
    }
}
