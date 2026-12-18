package com.example.ks.controller;

import com.example.ks.dao.UserDao;
import com.example.ks.util.PasswordUtil;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

@Controller
public class AuthController {

    private final UserDao userDao;

    public AuthController(UserDao userDao) {
        this.userDao = userDao;
    }

    /** 根路径：已登录去教室列表，未登录去登录页 */
    @GetMapping("/")
    public String index(HttpSession session) {
        return session.getAttribute("loginUser") == null ? "redirect:/login" : "redirect:/rooms";
    }

    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String username,
                        @RequestParam String password,
                        HttpSession session,
                        Model model) {
        Map<String, Object> user = userDao.findByUsername(username.trim());
        if (user == null || !PasswordUtil.verify(password, (String) user.get("password"))) {
            model.addAttribute("err", "用户名或密码错误");
            model.addAttribute("username", username);
            return "login";
        }
        user.remove("password");
        session.setAttribute("loginUser", user);
        return "redirect:/rooms";
    }

    @GetMapping("/register")
    public String registerPage() {
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String username,
                           @RequestParam String password,
                           @RequestParam String password2,
                           @RequestParam(required = false) String realName,
                           Model model) {
        String name = username == null ? "" : username.trim();
        if (name.length() < 3) {
            model.addAttribute("err", "用户名至少 3 个字符");
        } else if (password == null || password.length() < 6) {
            model.addAttribute("err", "密码至少 6 位");
        } else if (!password.equals(password2)) {
            model.addAttribute("err", "两次输入的密码不一致");
        } else if (userDao.exists(name)) {
            model.addAttribute("err", "该用户名已被注册");
        } else {
            // 系统里第一个注册的账号自动成为管理员
            String role = userDao.count() == 0 ? "ADMIN" : "TEACHER";
            userDao.insert(name, password, realName == null || realName.isBlank() ? name : realName.trim(), role);
            return "redirect:/login?ok=1";
        }
        model.addAttribute("username", name);
        model.addAttribute("realName", realName);
        return "register";
    }

    @GetMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/login";
    }
}
