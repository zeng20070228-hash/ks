package com.example.ks.controller;

import com.example.ks.dao.EquipmentDao;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 设备字典管理：列表 / 新增 / 编辑 / 保存 / 删除。
 * 设备名唯一；删除设备时外键会级联解除与教室的关联，删除前给出关联教室数量提示。
 */
@Controller
@RequestMapping("/equipments")
public class EquipmentController {

    private final EquipmentDao equipmentDao;

    public EquipmentController(EquipmentDao equipmentDao) {
        this.equipmentDao = equipmentDao;
    }

    // ---------------- 查 ----------------
    @GetMapping
    public String list(@RequestParam(required = false) String keyword, Model model) {
        List<Map<String, Object>> equipments = equipmentDao.search(keyword);

        model.addAttribute("equipments", equipments);
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        return "equipments";
    }

    // ---------------- 新增表单 ----------------
    @GetMapping("/new")
    public String createForm(Model model) {
        Map<String, Object> equipment = new LinkedHashMap<>();
        /* 所有键都要显式放进去：SpEL 对 Map 取不存在的键会抛异常 */
        equipment.put("equip_id", null);
        equipment.put("name", "");
        model.addAttribute("equipment", equipment);
        model.addAttribute("mode", "create");
        return "equipment-form";
    }

    // ---------------- 编辑表单 ----------------
    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable int id, Model model, RedirectAttributes ra) {
        Map<String, Object> equipment = equipmentDao.findById(id);
        if (equipment == null) {
            ra.addFlashAttribute("err", "设备不存在，可能已被删除");
            return "redirect:/equipments";
        }
        model.addAttribute("equipment", equipment);
        model.addAttribute("mode", "edit");
        model.addAttribute("roomCnt", equipmentDao.countRooms(id));
        return "equipment-form";
    }

    // ---------------- 保存（新增 / 修改） ----------------
    @PostMapping("/save")
    public String save(@RequestParam(required = false) Integer equipId,
                       @RequestParam(required = false) String name,
                       Model model, RedirectAttributes ra) {
        name = trim(name);

        String err = validate(name, equipId);
        if (err != null) {
            Map<String, Object> form = new LinkedHashMap<>();
            form.put("equip_id", equipId);
            form.put("name", name);
            model.addAttribute("equipment", form);
            model.addAttribute("mode", equipId == null ? "create" : "edit");
            model.addAttribute("err", err);
            if (equipId != null) {
                model.addAttribute("roomCnt", equipmentDao.countRooms(equipId));
            }
            return "equipment-form";
        }

        try {
            if (equipId == null) {
                equipmentDao.insert(name);
                ra.addFlashAttribute("msg", "已新增设备 " + name);
            } else if (equipmentDao.update(equipId, name) == 0) {
                ra.addFlashAttribute("err", "设备不存在，可能已被删除");
                return "redirect:/equipments";
            } else {
                ra.addFlashAttribute("msg", "已保存设备 " + name);
            }
        } catch (RuntimeException e) {
            model.addAttribute("equipment", Map.of(
                    "equip_id", equipId == null ? "" : equipId, "name", name));
            model.addAttribute("mode", equipId == null ? "create" : "edit");
            model.addAttribute("err", "保存失败：设备名称可能已被占用，或数据违反约束");
            return "equipment-form";
        }
        return "redirect:/equipments";
    }

    // ---------------- 删除 ----------------
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable int id, RedirectAttributes ra) {
        Map<String, Object> equipment = equipmentDao.findById(id);
        if (equipment == null) {
            ra.addFlashAttribute("err", "设备不存在，可能已被删除");
            return "redirect:/equipments";
        }
        String name = String.valueOf(equipment.get("name"));
        long roomCnt = equipmentDao.countRooms(id);

        equipmentDao.delete(id);
        if (roomCnt > 0) {
            ra.addFlashAttribute("msg", "已删除设备 " + name + "，同时解除了 " + roomCnt + " 间教室的关联");
        } else {
            ra.addFlashAttribute("msg", "已删除设备 " + name);
        }
        return "redirect:/equipments";
    }

    // ---------------- 内部 ----------------
    /** 返回错误提示，null 表示通过 */
    private String validate(String name, Integer equipId) {
        if (name.isEmpty()) return "设备名称不能为空";
        if (name.length() > 30) return "设备名称不能超过 30 个字符";
        if (equipmentDao.nameExists(name, equipId)) return "设备「" + name + "」已存在，请换一个名称";
        return null;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
