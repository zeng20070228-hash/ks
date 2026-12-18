package com.example.ks.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * 给每个页面带上当前模块标识，顶栏用它高亮对应的导航项。
 * <p>
 * Thymeleaf 3.1 起不再默认暴露 {@code #httpServletRequest}，模板里取不到 requestURI，
 * 所以这里统一算好并以 {@code nav} 放进模型。
 */
@ControllerAdvice
public class NavAdvice {

    @ModelAttribute("nav")
    public String nav(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri.startsWith("/schedules")) {
            return "schedules";
        }
        if (uri.startsWith("/room-schedule")) {
            return "arrange";
        }
        if (uri.startsWith("/borrows")) {
            return "borrows";
        }
        if (uri.startsWith("/rooms")) {
            return "rooms";
        }
        if (uri.startsWith("/teachers") || uri.startsWith("/courses")
                || uri.startsWith("/classes") || uri.startsWith("/equipments")) {
            return "base";
        }
        return "";
    }
}
